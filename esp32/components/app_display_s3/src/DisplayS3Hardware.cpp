/*
   S3 display hardware driver: ESP32-S3-4848S040 ST7701S RGB panel + GT911 touch.
   Uses LVGL for RGB panel refresh, 9-bit bit-banged SPI for ST7701S init
   (same sequence as the working Yoradio_lvgl reference), and I2C for touch.
*/

#include "appdisplay/DisplayS3Hardware.h"
#include "board.h"
#include "st7701_type9_ops.h"

#include <esp_lcd_panel_io.h>
#include <esp_lcd_panel_ops.h>
#include <esp_lcd_panel_rgb.h>
#include <driver/i2c_master.h>
#include <driver/gpio.h>
#include <driver/ledc.h>
#include <esp_lvgl_port.h>
#include <esp_private/gdma.h>
#include <esp_cache.h>
#include <esp_err.h>
#include <esp_flash.h>
#include <esp_log.h>
#include <esp_memory_utils.h>
#include <esp_rom_sys.h>
#include <esp_system.h>
#include <esp_timer.h>
#include <esp_heap_caps.h>
#include <esp_attr.h>
#include <esp32s3/rom/cache.h>
#include <freertos/FreeRTOS.h>
#include <freertos/queue.h>
#include <freertos/task.h>
#include <freertos/semphr.h>
#include <hal/dma_types.h>
#include <hal/gdma_ll.h>
#include <hal/lcd_ll.h>
#include <soc/lcd_cam_struct.h>

#include <algorithm>
#include <array>
#include <atomic>
#include <cstdlib>
#include <cmath>
#include <cstring>
#include <memory>
#include <utility>
#include <string>
#include <vector>

namespace appdisplay::s3 {

static const char *const TAG = "s3_display";

static constexpr uint16_t kWidth = 480;
static constexpr uint16_t kHeight = 480;
// Two bounce buffers of this many lines in internal RAM (2 x 15.4 KB). The LCD takes 0.73 ms for one: as long the
// PSRAM may keep the interrupt that fills the other waiting. The height must be a multiple of it.
static constexpr uint16_t kBounceLines = 16;
static constexpr size_t kFramebufferBytes = static_cast<size_t>(kWidth) * kHeight * sizeof(uint16_t);

// LCD panel handles
static esp_lcd_panel_handle_t s_rgb_panel_handle = nullptr;
static SemaphoreHandle_t s_lcd_mutex = nullptr;   // lcd_stop to lcd_go_on
static uint16_t *s_panel_fbs[2] = {};   // one on show, one LVGL draws the next picture in

/* What the LCD shows are whole pictures alone: its interrupt copies them (fill_bounce). Standing still that is LVGL's
   own. While a page follows the finger or slides, or a kept one stands for it, compose_task puts the next picture
   together in one of two of its own: one not done in time leaves the one before on show a little longer. */
static uint16_t *s_composed[2] = {};
static std::atomic<const uint16_t *> s_ready{nullptr};   // the picture to show from the next one on
static std::atomic<const uint16_t *> s_on{nullptr};      // the one the LCD gets
static SemaphoreHandle_t s_turn = nullptr;               // given as each picture begins
/* While pages move, the background they share rests: only what a page draws on it moves. Where that is, line by line:
   stretches, those close together as one. */
struct Part {
    uint16_t from, to;
    uint16_t glass;   // the background seen through this one (s_glass), 0: pixels of the page's own
};
static constexpr int kParts = 53;
struct alignas(64) Line {
    uint16_t count;
    Part part[kParts];
};
static constexpr int kGlasses = 16;
/* A translucent colour, as what it makes of each red, green and blue behind it: a glass button that moves takes its
   colour along, not the background it was drawn on. */
struct Glass {
    uint16_t red[32], green[64], blue[32];
    IRAM_ATTR uint16_t over(uint16_t c) const { return red[c >> 11] | green[c >> 5 & 63] | blue[c & 31]; }
};
/* Lines of the background as seen through a glass, those a page needs: to copy them is several times as fast as to work
   them out while the LCD waits. */
struct Seen {
    uint16_t *band[kHeight / kBounceLines];
    bool ready[kHeight];
};
static DRAM_ATTR Seen *s_seen[kGlasses + 1] = {};
static constexpr int kSeenBands = 45;   // of all of them together: 0.7 MB, one and a half pictures
static constexpr size_t kSeenFree = 1536 * 1024;   // ... and only while so much PSRAM stays free: a photo needs it more
static int s_seen_bands = 0;
struct GlassOf {
    uint16_t colour = 0;
    uint8_t mix = 0, base = 0;   // of 32; the glass it lies on, 0: the background itself
};
static DRAM_ATTR Glass *s_glass[kGlasses + 1] = {};   // from 1 on
static GlassOf s_glass_of[kGlasses + 1];
static int s_glass_count = 0;
static bool s_glass_full = false;
/* The translucent areas LVGL has drawn in a picture, in its order. */
struct Pane {
    int16_t x1, y1, x2, y2;   // the last pixels too
    uint16_t colour;
    uint8_t mix;
    int8_t on;                // the pane it lies on, -1: none
};
struct Panes {
    Pane pane[48];
    int count = 0;
};
static Panes s_panes[2];      // of LVGL's two pictures
struct Parts {
    Line *lines = nullptr;
    bool known = false;   // of the picture as it is now
};
static Parts s_parts[2];                        // of LVGL's two pictures
static std::atomic<const uint16_t *> s_background{nullptr};
static constexpr size_t kKeepFree = 768 * 1024;   // so much PSRAM stays free for answers; a photo makes its own room (display_make_room)
static constexpr size_t kKeepFreeRow = 512 * 1024;   // the row's kept pages are small, some 30 KB: for them less
static bool s_background_known = false;

/* A page's last picture, kept: what it draws on the background alone, and that packed: several pixels alike are kRun +
   how many and their colour, others how many and each. */
struct Stretch {
    uint16_t from, to, words;   // words: of its pixels, packed; or kThrough + its glass, and no pixels
};
struct Packed {
    uint32_t line[kHeight];   // where each begins in `data`: how many stretches, the stretches, their pixels
    uint16_t data[];
};
static constexpr uint16_t kRun = 0x8000, kThrough = 0x8000;
/* One of LVGL's pictures or a kept one; neither: nothing known of that page, the background alone. */
struct View {
    const uint16_t *full = nullptr;
    const Packed *packed = nullptr;
    uint32_t page = 0;        // whose it is (page_id); 0: not one that is kept
};

enum class Way : uint8_t {
    Still,    // the picture in front alone
    Follow,   // the page beside follows the finger
    Glide,    // on to its place, or back
};
struct Shown {
    Way way = Way::Still;
    View front;
    View head;                          // whose upper lines stand: its own, past half the way the coming one's, before it is drawn those of the sheet before
    View coming;                        // the page beside it
    int at = 0;                            // how far it is in, in pixels: from the right, below 0 from the left
    int to = 0;                            // where it glides to: +-kWidth, 0 back
    int place = 0, speed = 0;              // the same in 1/256 pixels, and how far it goes a picture
    View side[2];                       // while following: what is on the right, on the left
    bool has[2] = {};
    int down_x = 0;                        // where the finger started to pull
    int stands = 0;                        // so many of the upper lines stay: the title and the cross of a page's sheets
    bool waiting = false;                  // in front is a kept picture until LVGL has drawn that page
    int waited = 0;                        // so many pictures already
    const Line *head_lines = nullptr;
    const Line *front_lines = nullptr;     // unknown: all of it moves, the background too
    const Line *coming_lines = nullptr;
    const uint16_t *seen = nullptr;        // LVGL's last picture, whose it is, and whether LVGL still waits for the other
    uint32_t seen_page = 0;
    bool pending = false;
    // what the tasks ask for, from the next picture on
    enum class Ask : uint8_t { Nothing, Jump } ask = Ask::Nothing;
    View asked;
    int asked_from = 0;
    uint16_t blank = 0;
};
/* The dots (display_dots) by page; with s_show_lock. */
struct DotsOf {
    uint32_t page = 0;
    Dots dots;
    bool ahead = false;   // reckoned before the page was drawn
};
static DotsOf s_dots[64];
static int s_dots_used = 0;
/* Those on show, worked out for each picture; positions in 1/256 pixels. */
struct DotsShown {
    int count = 0, alpha = 0;              // alpha: of 256
    int first = 0, step = 0, lit = 0;      // the first one's middle, from one to the next, the lit one's middle
    int cy = 0;
    uint16_t colour = 0;
};
/* A ring turning over the picture while the page asked for is drawn, or in a page pulled in before it is. */
struct Ring {
    int x = 0, y = 0, strength = 0;        // its middle; of 256, 0: none
    uint8_t turn = 0;                      // of 256
};
static Ring s_ring_next, s_ring_shown;     // as the dots
static constexpr int kRingReach = 24;
/* A quarter of it, from the middle to the right and down: how much of the picture stays under the disc, how much of a
   pixel the ring covers, and where on the ring it is (0..64). */
struct RingAt { uint8_t keep, cover, angle; };
static RingAt s_ring_at[kRingReach + 1][kRingReach + 1];
static struct Busy {
    uint32_t page = 0;
    int x = 0, y = 0;
    int64_t since = 0;
} s_busy;                                  // with s_show_lock
static DotsShown s_dots_next, s_dots_shown;   // for the next picture; the interrupt's, taken over as one begins
static portMUX_TYPE s_dots_lock = portMUX_INITIALIZER_UNLOCKED;
static constexpr int kDotReach = 6;
/* How much of a pixel a dot covers, of 255: small and lit, by the line from its middle and by half pixels across. */
static uint8_t s_dot_cover[2][2 * kDotReach + 1][4 * kDotReach + 3];

static Shown s_show;                       // compose_task's; others change `way` and what belongs to it with the lock
static portMUX_TYPE s_show_lock = portMUX_INITIALIZER_UNLOCKED;
static const Packed *s_composing[3] = {};   // what compose_task reads just now, with the lock
static std::atomic<int> s_moving_lines{kHeight};   // those above what stands still (display_stand)
static constexpr int kWaitPictures = 60;   // 1.4 s without the page asked for: what LVGL has
/* touch_task: where the finger is, without a way round by the display's task, and how fast: the chip looks at it at
   other times than the LCD begins a picture, so where it is by then is reckoned. With s_show_lock. */
struct Finger {
    int x = 0;
    int speed = 0;                         // 1/256 pixels a millisecond
    int64_t us = 0;
};
static Finger s_finger;
static std::atomic<const uint16_t *> s_next{nullptr};   // the picture to show next, from when it is drawn
static std::atomic<uint32_t> s_next_id{0};     // whose it is
static std::atomic<int> s_next_from{0};    // it is a page that slides in: 1 from the right, -1 from the left, 0 at once
static SemaphoreHandle_t s_shown = nullptr;    // given once it is there, and the one before free
static int s_page_from = 0;                // display_page: for the picture LVGL draws next
static uint32_t s_page_id = 0;
static bool s_page_drawing = false;

// The last picture of the pages visited: to pull in beside the one on show, and to show at once when one is opened. The
// one not seen longest gives way.
struct Kept {
    std::string page;
    Packed *picture = nullptr;
    uint32_t used = 0;
    bool row = false;   // of the swipe row: the others give way first
    bool stale = false;
};
static std::vector<Kept> s_kept;
static std::vector<Packed *> s_gone;       // to be freed once the LCD does not show them any more
static uint32_t s_kept_used = 0;
static SemaphoreHandle_t s_framebuffer_mutex = nullptr;
static i2c_master_bus_handle_t s_i2c_bus_handle = nullptr;
static i2c_master_dev_handle_t s_touch_dev_handle = nullptr;
static lv_display_t *s_lvgl_display = nullptr;

// Touch: what touch_task saw, for display_get_touch
struct TouchSample {
    int16_t x = 0, y = 0;
    bool pressed = false;
    int64_t ms = 0;
};
static bool s_touch_initialized = false;
static QueueHandle_t s_touch_queue = nullptr;
static void (*s_touch_notify)() = nullptr;

// GT911 register definitions (matching TAMC_GT911.h)
#define GT911_CONFIG_START          0x8047
#define GT911_CONFIG_VERSION        0x8047
#define GT911_X_OUTPUT_MAX_LOW      0x8048
#define GT911_X_OUTPUT_MAX_HIGH     0x8049
#define GT911_Y_OUTPUT_MAX_LOW      0x804A
#define GT911_Y_OUTPUT_MAX_HIGH     0x804B
#define GT911_TOUCH_NUMBER          0x804C
#define GT911_CONFIG_CHKSUM         0x80FF
#define GT911_CONFIG_FRESH          0x8100
#define GT911_CONFIG_SIZE           (0xFF - 0x46)  // 185 bytes: 0x8047..0x80FF
#define GT911_PRODUCT_ID            0x8140
#define GT911_POINT_INFO            0x814E
#define GT911_POINT_1               0x814F

// TAMC rotation codes
#define ROTATION_LEFT      0
#define ROTATION_INVERTED  1
#define ROTATION_RIGHT     2
#define ROTATION_NORMAL    3

// ---------------------------------------------------------------------------
// ST7701S 9-bit software SPI init (board pins CS=39, SCK=48, SDA=47)
// ---------------------------------------------------------------------------

static inline void spiMosiHigh() { gpio_set_level(board::PIN_LCD_SPI_MOSI, 1); }
static inline void spiMosiLow() { gpio_set_level(board::PIN_LCD_SPI_MOSI, 0); }
static inline void spiSckHigh() { gpio_set_level(board::PIN_LCD_SPI_CLK, 1); }
static inline void spiSckLow() { gpio_set_level(board::PIN_LCD_SPI_CLK, 0); }
static inline void csLow() { gpio_set_level(board::PIN_LCD_SPI_CS, 0); }
static inline void csHigh() { gpio_set_level(board::PIN_LCD_SPI_CS, 1); }

static void write9BitCommand(uint8_t c) {
    // D/C bit = 0 (command)
    spiMosiLow();
    spiSckHigh();
    spiSckLow();
    uint8_t bit = 0x80;
    while (bit) {
        if (c & bit) {
            spiMosiHigh();
        } else {
            spiMosiLow();
        }
        spiSckHigh();
        bit >>= 1;
        spiSckLow();
    }
}

static void write9BitData(uint8_t d) {
    // D/C bit = 1 (data)
    spiMosiHigh();
    spiSckHigh();
    spiSckLow();
    uint8_t bit = 0x80;
    while (bit) {
        if (d & bit) {
            spiMosiHigh();
        } else {
            spiMosiLow();
        }
        spiSckHigh();
        bit >>= 1;
        spiSckLow();
    }
}

static bool init_control_bus_pins() {
    gpio_config_t io_conf = {};
    io_conf.pin_bit_mask = (1ULL << board::PIN_LCD_SPI_CS) |
                           (1ULL << board::PIN_LCD_SPI_CLK) |
                           (1ULL << board::PIN_LCD_SPI_MOSI);
    io_conf.mode = GPIO_MODE_OUTPUT;
    io_conf.pull_up_en = GPIO_PULLUP_DISABLE;
    io_conf.pull_down_en = GPIO_PULLDOWN_DISABLE;
    io_conf.intr_type = GPIO_INTR_DISABLE;
    if (gpio_config(&io_conf) != ESP_OK) {
        return false;
    }
    csHigh();
    spiSckLow();
    spiMosiLow();
    return true;
}

// Mirror Arduino_DataBus::batchOperation for the Type9 opcode subset used here.
static bool replay_type9_ops() {
    static_assert(kType9GfxEncodedBytes == 271u, "Type9 encoded size must stay 271");
    static_assert(kType9GfxHighLevelOps == 55u, "Type9 high-level op count must stay 55");

    const uint8_t *operations = kType9GfxEncoded;
    const size_t len = kType9GfxEncodedBytes;
    for (size_t i = 0; i < len; ++i) {
        uint8_t l = 0;
        switch (operations[i]) {
            case kBeginWrite:
                csLow();
                break;
            case kWriteC8D16:
                l++;
                /* fall through */
            case kWriteC8D8:
                l++;
                /* fall through */
            case kWriteCommand8:
                write9BitCommand(operations[++i]);
                break;
            case kWriteBytes:
                l = operations[++i];
                break;
            case kEndWrite:
                csHigh();
                break;
            case kDelay:
                vTaskDelay(pdMS_TO_TICKS(operations[++i]));
                break;
            default:
                ESP_LOGE(TAG, "Unknown Type9 opcode at %u: %u",
                         static_cast<unsigned>(i), static_cast<unsigned>(operations[i]));
                return false;
        }
        while (l--) {
            write9BitData(operations[++i]);
        }
    }
    return true;
}

static bool soft_reset_panel() {
    csLow();
    write9BitCommand(0x01);
    csHigh();
    vTaskDelay(pdMS_TO_TICKS(120));
    return true;
}

// ---------------------------------------------------------------------------
// RGB panel
// ---------------------------------------------------------------------------

static bool fill_rgb565(uint16_t color) {
    const size_t pixels = static_cast<size_t>(kWidth) * kHeight;
    for (uint16_t *framebuffer : s_panel_fbs) {
        if (!framebuffer) {
            return false;
        }
        std::fill_n(framebuffer, pixels, color);
    }
    return true;
}

static uint32_t page_id(const std::string &page) {
    if (page.empty())
        return 0;
    const size_t mark = page.rfind('#');   // "page#sheet": the sheets of a page differ in the lowest byte alone
    const int sheet = mark == std::string::npos ? 0 : std::atoi(page.c_str() + mark + 1);
    return static_cast<uint32_t>(std::hash<std::string>{}(page.substr(0, mark))) << 8 | (sheet & 127) << 1 | 1;
}

static IRAM_ATTR const Line *lines_of(const View &picture) {
    for (int i = 0; i < 2; i++)
        if (picture.full == s_panel_fbs[i])
            return s_parts[i].known ? s_parts[i].lines : nullptr;
    return nullptr;
}

// Whether a pixel is one of the page's own: the tiles' pictures differ here and there from the background by the last bit
// alone. Taken for the page's it would leave a fringe of the background around a tile that moves.
static inline bool differs(uint16_t a, uint16_t b) {
    return a != b && (std::abs((a >> 11) - (b >> 11)) > 1 || std::abs((a >> 5 & 63) - (b >> 5 & 63)) > 2 ||
                      std::abs((a & 31) - (b & 31)) > 1);
}

// The glass of this colour on that one; 0 when there are too many.
static uint8_t glass_of(uint16_t colour, uint8_t mix, uint8_t base) {
    for (int i = 1; i <= s_glass_count; i++)
        if (const GlassOf &g = s_glass_of[i]; g.colour == colour && g.mix == mix && g.base == base)
            return static_cast<uint8_t>(i);
    if (s_glass_count == kGlasses) {
        s_glass_full = true;
        return 0;
    }
    Glass *&made = s_glass[s_glass_count + 1];
    if (!made)
        made = static_cast<Glass *>(heap_caps_malloc(sizeof(Glass), MALLOC_CAP_SPIRAM));
    if (!made)
        return 0;
    const auto fill = [&](uint16_t *to, int count, int shift, const uint16_t *below) {
        const int c = colour >> shift & (count - 1);
        for (int i = 0; i < count; i++) {
            const int was = below ? below[i] >> shift : i;
            to[i] = static_cast<uint16_t>((was + ((c - was) * mix >> 5)) << shift);   // as lv_color_16_16_mix
        }
    };
    const Glass *const below = base ? s_glass[base] : nullptr;
    fill(made->red, 32, 11, below ? below->red : nullptr);
    fill(made->green, 64, 5, below ? below->green : nullptr);
    fill(made->blue, 32, 0, below ? below->blue : nullptr);
    if (Seen *const seen = s_seen[s_glass_count + 1])   // of another colour before
        std::fill(std::begin(seen->ready), std::end(seen->ready), false);
    s_glass_of[++s_glass_count] = {colour, mix, base};
    return static_cast<uint8_t>(s_glass_count);
}

static void add_pane(Panes &panes, const lv_area_t &area, lv_color_t colour, lv_opa_t opa) {
    if (opa <= LV_OPA_MIN || opa >= LV_OPA_MAX || panes.count == static_cast<int>(std::size(panes.pane)) ||
        area.x2 - area.x1 < 8 || area.x1 < 0 || area.x2 >= kWidth || area.y1 > area.y2)
        return;
    int on = panes.count - 1;
    for (; on >= 0; on--)
        if (const Pane &p = panes.pane[on]; p.x1 <= area.x1 && p.x2 >= area.x2 && p.y1 <= area.y1 && p.y2 >= area.y2)
            break;
    panes.pane[panes.count++] = {static_cast<int16_t>(area.x1), static_cast<int16_t>(area.y1), static_cast<int16_t>(area.x2),
                                 static_cast<int16_t>(area.y2), lv_color_to_u16(colour), static_cast<uint8_t>((opa + 4) >> 3),
                                 static_cast<int8_t>(on)};
}

// Notes the translucent areas of what LVGL has just drawn. Later its objects may be another page's already.
static void find_panes(Panes &panes, const lv_obj_t *obj) {
    if (!obj || lv_obj_has_flag(obj, LV_OBJ_FLAG_HIDDEN))
        return;
    lv_area_t area;
    lv_obj_get_coords(obj, &area);
    if (lv_obj_get_style_bg_grad_dir(obj, LV_PART_MAIN) == LV_GRAD_DIR_NONE)
        add_pane(panes, area, lv_obj_get_style_bg_color(obj, LV_PART_MAIN), lv_obj_get_style_bg_opa(obj, LV_PART_MAIN));
    if (const int width = lv_obj_get_style_border_width(obj, LV_PART_MAIN); width > 0) {
        const lv_color_t colour = lv_obj_get_style_border_color(obj, LV_PART_MAIN);
        const lv_opa_t opa = lv_obj_get_style_border_opa(obj, LV_PART_MAIN);
        add_pane(panes, {area.x1, area.y1, area.x2, area.y1 + width - 1}, colour, opa);
        add_pane(panes, {area.x1, area.y2 - width + 1, area.x2, area.y2}, colour, opa);
    }
    for (uint32_t i = 0, count = lv_obj_get_child_count(obj); i < count; i++)
        find_panes(panes, lv_obj_get_child(obj, static_cast<int32_t>(i)));
}

// The next stretch of a line; 0 as `glass`: the page's own pixels.
static void add_part(Line &line, int from, int to, int glass) {
    constexpr int kJoin = 4;   // so many pixels of background or glass between at most: one part
    Part *last = line.count ? &line.part[line.count - 1] : nullptr;
    if (!glass && last) {
        if (last->glass && line.count > 1 && last->to - last->from <= kJoin && from - last->to <= kJoin &&
            !last[-1].glass && last->from - last[-1].to <= kJoin) {
            line.count--;
            last--;
        }
        if (!last->glass && from - last->to <= kJoin) {
            last->to = static_cast<uint16_t>(to);
            return;
        }
    }
    if (line.count == kParts) {   // the rest of the line as it was drawn
        last->glass = 0;
        last->to = static_cast<uint16_t>(to);
        return;
    }
    line.part[line.count++] = {static_cast<uint16_t>(from), static_cast<uint16_t>(to), static_cast<uint16_t>(glass)};
}

// Gets line `y` of the background ready as seen through a glass; without the memory it is worked out as it is needed.
static void see_through(int glass, int y) {
    Seen *&seen = s_seen[glass];
    if (seen && seen->ready[y])
        return;
    if (heap_caps_get_free_size(MALLOC_CAP_SPIRAM) < kSeenFree)
        return;
    if (!seen)
        seen = static_cast<Seen *>(heap_caps_calloc(1, sizeof(Seen), MALLOC_CAP_SPIRAM));
    if (!seen)
        return;
    uint16_t *&band = seen->band[y / kBounceLines];
    if (!band) {
        if (s_seen_bands == kSeenBands)
            return;
        band = static_cast<uint16_t *>(heap_caps_aligned_alloc(64, kBounceLines * kWidth * sizeof(uint16_t), MALLOC_CAP_SPIRAM));
        if (!band)
            return;
        s_seen_bands++;
    }
    uint16_t *const line = band + y % kBounceLines * kWidth;
    const uint16_t *const back = s_background + y * kWidth;
    std::transform(back, back + kWidth, line, [&g = *s_glass[glass]](uint16_t c) { return g.over(c); });
    seen->ready[y] = true;
}

/* What lies on the background, line by line from the top: LVGL's picture with its translucent areas. */
struct Finder {
    const Panes &panes;
    uint8_t glass[std::size(s_panes[0].pane)] = {};
    uint8_t through[kWidth] = {};   // the glass at each pixel of the line
    bool begun = false;

    explicit Finder(const Panes &of) : panes(of) {
        for (int i = 0; i < panes.count; i++) {
            const Pane &p = panes.pane[i];
            if (p.on < 0 || glass[p.on])
                glass[i] = glass_of(p.colour, p.mix, p.on < 0 ? 0 : glass[p.on]);
        }
    }

    void find(const uint16_t *const a, int y, Line &line) {
        const uint16_t *const b = s_background + y * kWidth;
        line.count = 0;
        bool any = false, anew = !begun;
        begun = true;
        for (int i = 0; i < panes.count; i++) {
            any |= glass[i] && y >= panes.pane[i].y1 && y <= panes.pane[i].y2;
            anew |= y == panes.pane[i].y1 || y == panes.pane[i].y2 + 1;
        }
        if (any && anew) {
            std::fill(std::begin(through), std::end(through), 0);
            for (int i = 0; i < panes.count; i++)
                if (const Pane &p = panes.pane[i]; y >= p.y1 && y <= p.y2)
                    std::fill(through + p.x1, through + p.x2 + 1, glass[i]);
        }
        int kind = -1, from = 0;   // -1: background, 0: the page's own, above: glass
        for (int x = 0; x < kWidth; x++) {
            const int g = any ? through[x] : 0;
            if (!g && kind < 0 && !(x & 1)) {   // most of a line: two pixels at a time
                while (x + 2 < kWidth && *reinterpret_cast<const uint32_t *>(a + x) == *reinterpret_cast<const uint32_t *>(b + x) &&
                       !(any && (through[x + 1] || through[x + 2])))
                    x += 2;
            }
            const bool plain = !differs(a[x], b[x]);
            int now = plain ? -1 : 0;
            if (g && !differs(a[x], s_glass[g]->over(b[x])))
                now = plain && kind < 0 ? -1 : g;   // hardly to be told apart: as the pixel before
            if (now == kind)
                continue;
            if (kind >= 0)
                add_part(line, from, x, kind);
            kind = now;
            from = x;
        }
        if (kind >= 0)
            add_part(line, from, kWidth, kind);
        for (int i = 0; i < line.count; i++)
            if (const Part &p = line.part[i]; p.glass && p.to - p.from >= 24)
                see_through(p.glass, y);
    }
};

// Finds what one of LVGL's pictures draws on the background: about 20 ms.
static const Line *find_parts(const uint16_t *picture) {
    if (!s_background_known)
        return nullptr;
    const int which = picture == s_panel_fbs[0] ? 0 : 1;
    Parts &parts = s_parts[which];
    if (parts.known)
        return parts.lines;
    if (!parts.lines)
        parts.lines = static_cast<Line *>(heap_caps_aligned_alloc(64, kHeight * sizeof(Line), MALLOC_CAP_SPIRAM));
    if (!parts.lines)
        return nullptr;
    Finder finder(s_panes[which]);
    for (int y = 0; y < kHeight; y++)
        finder.find(picture + y * kWidth, y, parts.lines[y]);
    parts.known = true;
    return parts.lines;
}

static void forget_parts(const uint16_t *picture) {
    s_parts[picture == s_panel_fbs[0] ? 0 : 1].known = false;
}

static IRAM_ATTR void show_still(Shown &w, const View &picture, bool waiting) {
    w.front = picture;
    w.coming = {};
    w.way = Way::Still;
    w.at = w.place = w.speed = 0;
    w.waiting = waiting;
    w.waited = 0;
}

static IRAM_ATTR void glide_in(Shown &w, const View &picture, int from) {
    w.coming = picture;
    w.way = Way::Glide;
    w.to = from > 0 ? kWidth : -kWidth;
    w.at = w.place = w.speed = 0;
}

static bool empty(const View &v) { return v.page && !v.full && !v.packed; }   // no picture of it yet
static bool same_page(uint32_t a, uint32_t b) { return (a ^ b) < 256; }       // page_id: two of its sheets

static IRAM_ATTR const Dots *dots_of(uint32_t page) {
    if (page != 0)
        for (const DotsOf &d : s_dots)
            if (d.page == page)
                return d.dots.count > 0 ? &d.dots : nullptr;
    return nullptr;
}

// The dots for the picture that begins: between those of the page in front and of the one beside it.
static DotsShown place_dots(const Shown &w) {
    DotsShown s;
    const int far = std::abs(w.at);
    const Dots *a = dots_of(w.front.page), *b = far > 0 ? dots_of(w.coming.page) : nullptr;
    if (!a && !b)
        return s;
    int lit;
    s.alpha = 256;
    if (a && b && a->count == b->count) {
        lit = a->lit * 256 + (b->lit - a->lit) * 256 * far / kWidth;
    } else {
        if (a && b)
            (far * 2 < kWidth ? b : a) = nullptr;
        else if (far > 0)
            s.alpha = std::max(0, 256 - 512 * (a ? far : kWidth - far) / kWidth);   // gone half way to a page without
        lit = (a ? a : b)->lit * 256;
    }
    const Dots &d = a ? *a : *b;
    s.step = d.count > 1 ? std::min(6554, (kWidth - 40) * 256 / (d.count - 1)) : 0;   // 25.6 pixels
    s.first = d.cx * 256 - (d.count - 1) * s.step / 2;
    s.lit = s.first + static_cast<int>(static_cast<int64_t>(lit) * s.step / 256);
    s.cy = d.cy;
    s.colour = d.colour;
    s.count = s.alpha > 0 ? d.count : 0;
    return s;
}

// The dots' part of `count` lines from `y` on, over what is there.
static IRAM_ATTR void put_dots(uint16_t *lines, int y, int count) {
    const DotsShown &s = s_dots_shown;
    if (s.count == 0 || y > s.cy + kDotReach || y + count <= s.cy - kDotReach)
        return;
    const int r = s.colour >> 11, g = s.colour >> 5 & 63, b = s.colour & 31;
    for (int line = std::max(y, s.cy - kDotReach), end = std::min(y + count, s.cy + kDotReach + 1); line < end; line++) {
        uint16_t *const to = lines + (line - y) * kWidth;
        for (int k = 0; k <= s.count; k++) {
            const int half = ((k < s.count ? s.first + k * s.step : s.lit) + 64) / 128;   // its middle, in half pixels
            const uint8_t *const cover = s_dot_cover[k < s.count ? 0 : 1][line - s.cy + kDotReach];
            for (int x = std::max(0, half / 2 - kDotReach), last = std::min(kWidth - 1, half / 2 + kDotReach); x <= last; x++) {
                const int a = cover[2 * x - half + 2 * kDotReach + 1] * s.alpha >> 8;
                if (a == 0)
                    continue;
                const int was = to[x], wr = was >> 11, wg = was >> 5 & 63, wb = was & 31;
                to[x] = static_cast<uint16_t>((wr + ((r - wr) * a + 127) / 255) << 11 | (wg + ((g - wg) * a + 127) / 255) << 5 |
                                              (wb + ((b - wb) * a + 127) / 255));
            }
        }
    }
}

static Ring place_ring(const Shown &w) {
    constexpr int kAfter = 300, kIn = 150;   // ms
    const int64_t now = esp_timer_get_time();
    Ring r;
    r.turn = static_cast<uint8_t>(now / 3906);   // once a second
    r.y = kHeight / 2;
    if (s_busy.page == w.front.page || now - s_busy.since > 5'000'000)
        s_busy.page = 0;
    if (w.at != 0 && empty(w.coming)) {
        r.x = kWidth / 2 + (w.at > 0 ? kWidth : -kWidth) - w.at;
        r.strength = 256;
    } else if (empty(w.front)) {
        r.x = kWidth / 2 - w.at;
        r.strength = 256;
    } else if (s_busy.page && w.way == Way::Still) {
        r.x = s_busy.x;
        r.y = s_busy.y;
        r.strength = static_cast<int>(std::clamp<int64_t>((now - s_busy.since) / 1000 - kAfter, 0, kIn)) * 256 / kIn;
    }
    return r;
}

// The ring's part of `count` lines from `y` on: a dark disc, on it the ring with a tail.
static IRAM_ATTR void put_ring(uint16_t *lines, int y, int count) {
    const Ring &s = s_ring_shown;
    if (s.strength == 0 || y > s.y + kRingReach || y + count <= s.y - kRingReach)
        return;
    const int left = std::max(0, s.x - kRingReach), right = std::min(kWidth - 1, s.x + kRingReach);
    for (int line = std::max(y, s.y - kRingReach), end = std::min(y + count, s.y + kRingReach + 1); line < end; line++) {
        uint16_t *const to = lines + (line - y) * kWidth;
        const int dy = line - s.y;
        for (int x = left; x <= right; x++) {
            const int dx = x - s.x;
            const RingAt &at = s_ring_at[std::abs(dy)][std::abs(dx)];
            const int gone = (255 - at.keep) * s.strength >> 8;
            if (gone == 0)
                continue;
            const int angle = dy >= 0 ? (dx >= 0 ? at.angle : 128 - at.angle) : (dx < 0 ? 128 + at.angle : 256 - at.angle);
            const int behind = static_cast<uint8_t>(s.turn - angle);
            const int light = at.cover * std::max(48, 255 - behind) / 255 * s.strength >> 8;
            const int keep = (255 - gone) * (255 - light) / 255, was = to[x];
            const int r = ((was >> 11) * keep + 31 * light) / 255, g = ((was >> 5 & 63) * keep + 63 * light) / 255,
                      b = ((was & 31) * keep + 31 * light) / 255;
            to[x] = static_cast<uint16_t>(r << 11 | g << 5 | b);
        }
    }
}

static void init_ring() {
    for (int y = 0; y <= kRingReach; y++)
        for (int x = 0; x <= kRingReach; x++) {
            const float far = std::sqrt(static_cast<float>(x * x + y * y));
            s_ring_at[y][x] = {static_cast<uint8_t>(255 - 165 * std::clamp(kRingReach - far, 0.f, 1.f)),
                               static_cast<uint8_t>(255 * std::clamp(2.f - std::abs(far - 14.f), 0.f, 1.f)),
                               static_cast<uint8_t>(std::atan2(static_cast<float>(y), static_cast<float>(x)) / 6.2831853f * 256.f)};
        }
}

static void init_dots() {
    init_ring();
    for (int lit = 0; lit < 2; lit++)
        for (int y = -kDotReach; y <= kDotReach; y++)
            for (int half = 0; half < 4 * kDotReach + 3; half++) {
                const float x = (half - 2 * kDotReach - 1) / 2.f, radius = lit ? 5.5f : 3.f;
                s_dot_cover[lit][y + kDotReach][half] =
                    static_cast<uint8_t>(std::clamp(radius + 0.5f - std::sqrt(x * x + y * y), 0.f, 1.f) * 255 + 0.5f);
            }
}

static uint32_t s_dots_last_id = 0;
static Dots s_dots_last;

void display_dots_forget() {
    portENTER_CRITICAL(&s_show_lock);
    std::fill(std::begin(s_dots), std::end(s_dots), DotsOf{});
    s_dots_used = 0;
    portEXIT_CRITICAL(&s_show_lock);
    s_dots_last_id = 0;
}

static void note_dots(uint32_t id, const Dots &dots, bool ahead) {
    portENTER_CRITICAL(&s_show_lock);
    DotsOf *at = std::find_if(std::begin(s_dots), std::end(s_dots), [&](const DotsOf &d) { return d.page == id; });
    if (at == std::end(s_dots) && dots.count > 0)
        at = &s_dots[s_dots_used++ % std::size(s_dots)];
    else if (at == std::end(s_dots) || (ahead && !at->ahead))
        at = nullptr;
    if (at)
        *at = {id, dots, ahead};
    portEXIT_CRITICAL(&s_show_lock);
}

void display_dots_ahead(const std::string &page, const Dots &dots) { note_dots(page_id(page), dots, true); }

bool display_dots(const std::string &page, const Dots &dots) {
    const uint32_t id = page_id(page);
    if (id == s_dots_last_id && dots == s_dots_last)   // asked with every round of the display's task
        return false;
    s_dots_last_id = id;
    s_dots_last = dots;
    note_dots(id, dots, false);
    return true;
}

// A new picture begins: where the page beside it is now, or the picture drawn meanwhile. True when LVGL may draw in the
// one before: it is not on show any more.
static bool next_picture() {
    Shown &w = s_show;
    portENTER_CRITICAL(&s_show_lock);
    const uint16_t *next = s_next.load(std::memory_order_acquire);
    const bool drawn = next != w.seen;
    if (drawn) {
        w.seen = next;
        w.seen_page = s_next_id.load(std::memory_order_relaxed);
        w.pending = true;
    }
    if (w.ask == Shown::Ask::Jump) {
        if (w.asked_from == 0)
            show_still(w, w.asked, true);
        else
            glide_in(w, w.asked, w.asked_from);
    }
    w.ask = Shown::Ask::Nothing;
    if (drawn) {
        const View picture{w.seen, nullptr, w.seen_page};
        const int from = s_next_from.load(std::memory_order_relaxed);
        if (w.way == Way::Glide && w.to != 0 && picture.page && picture.page == w.coming.page)
            w.coming = picture;   // the page on its way, drawn: in place of the picture kept
        else if (w.way == Way::Still && from != 0 && picture.page != w.front.page)
            glide_in(w, picture, from);
        else if (!w.waiting || !picture.page || picture.page == w.front.page) {   // else: still the page before
            w.front = picture;
            w.waiting = false;
        }
    }
    if (w.way == Way::Follow) {
        const int ahead = static_cast<int>(std::min<int64_t>(esp_timer_get_time() - s_finger.us + 12000, 36000));
        const int x = s_finger.x + s_finger.speed * (ahead / 100) / 10 / 256;
        int at = std::clamp(w.down_x - x, -kWidth, +kWidth) / 2 * 2;
        const int side = at > 0 ? 0 : 1;
        if (!w.has[side])
            at = 0;
        w.speed = (w.speed + (at - w.at) * 256) / 2;
        w.at = at;
        w.place = at * 256;
        w.coming = w.side[side];
    } else if (w.way == Way::Glide) {   // a spring without a swing: on as fast as the finger was, slower towards its place
        const int left = w.place - w.to * 256;
        w.speed = std::clamp(w.speed - left * 41 / 256 - w.speed * 164 / 256, -120 * 256, 120 * 256);
        const int now = left + w.speed;
        if (std::abs(now) <= 6 * 256 || (now > 0) != (left > 0)) {
            if (w.to != 0)
                show_still(w, w.coming, !w.coming.full);
            else
                show_still(w, w.front, w.waiting);
        } else {
            w.place = w.to * 256 + now;
            w.at = w.place / 512 * 2;
        }
    } else if (w.waiting && ++w.waited > kWaitPictures) {
        show_still(w, {w.seen, nullptr, w.seen_page}, false);
    }
    w.front_lines = lines_of(w.front);
    w.coming_lines = lines_of(w.coming);
    if (!empty(w.front))
        w.head = w.front;
    else if (!same_page(w.head.page, w.front.page) || (w.head.full && w.head.full != w.seen))   // LVGL draws in that one
        w.head = same_page(w.seen_page, w.front.page) ? View{w.seen, nullptr, w.seen_page} : View{};
    const bool stays = w.at != 0 ? same_page(w.front.page, w.coming.page) : empty(w.front);
    if (stays && std::abs(w.at) > kWidth / 2 && !empty(w.coming))   // the title may be the sheet's own: a day's
        w.head = w.coming;
    w.head_lines = lines_of(w.head);
    const Dots *const own = stays && (w.head.full || w.head.packed) ? dots_of(w.front.page) : nullptr;
    w.stands = own ? own->top : 0;
    const DotsShown dots = place_dots(w);
    const Ring ring = place_ring(w);
    portENTER_CRITICAL(&s_dots_lock);
    s_dots_next = dots;
    s_ring_next = ring;
    portEXIT_CRITICAL(&s_dots_lock);
    const uint16_t *const other = s_panel_fbs[w.seen == s_panel_fbs[0] ? 1 : 0];
    const bool free = w.pending && w.front.full != other && w.coming.full != other && s_on.load() != other;
    if (free)
        w.pending = false;
    portEXIT_CRITICAL(&s_show_lock);
    return free;
}

// Pixels `from` to `end` of a packed stretch whose first one goes to `to`.
static IRAM_ATTR void put_packed(uint16_t *to, const uint16_t *data, int from, int end) {
    for (int x = 0; x < end;) {
        const int count = *data & ~kRun, a = std::max(x, from), b = std::min(x + count, end);
        const bool run = *data++ & kRun;
        if (a < b && run) {
            const uint16_t colour = *data;
            const uint32_t two = colour * 0x10001u;
            uint16_t *p = to + a, *const last = to + b;
            if (reinterpret_cast<uintptr_t>(p) & 2)
                *p++ = colour;
            for (; p + 1 < last; p += 2)
                *reinterpret_cast<uint32_t *>(p) = two;
            if (p < last)
                *p = colour;
        } else if (a < b) {
            std::memcpy(to + a, data + (a - x), (b - a) * 2);
        }
        data += run ? 1 : count;
        x += count;
    }
}

static IRAM_ATTR void put_background(uint16_t *to, const uint16_t *back, int from, int end) {
    if (back)
        std::memcpy(to + from, back + from, (end - from) * 2);
    else
        std::fill(to + from, to + end, s_show.blank);
}

// The background seen through a glass.
static IRAM_ATTR void put_glass(uint16_t *to, const uint16_t *back, int from, int end, int glass, int y) {
    const Glass &g = *s_glass[glass];
    if (!back)
        std::fill(to + from, to + end, g.over(s_show.blank));
    else if (const Seen *const seen = s_seen[glass]; seen && seen->ready[y])
        std::memcpy(to + from, seen->band[y / kBounceLines] + y % kBounceLines * kWidth + from, (end - from) * 2);
    else
        for (; from < end; from++)
            to[from] = g.over(back[from]);
}

// What a page draws on line `y` of the background, moved by `by` pixels, and the background up to it from `at` on, where
// the line is done so far. No pixel is read that something covers: the PSRAM is what takes the time.
static IRAM_ATTR int put_parts(uint16_t *to, const uint16_t *back, int at, const View &picture, const Line *lines, int y, int by) {
    static DRAM_ATTR const Part kWhole{0, kWidth, 0};
    int count = 1;
    const Part *part = &kWhole;
    if (picture.packed) {
        const uint16_t *data = picture.packed->data + picture.packed->line[y];
        const auto *stretch = reinterpret_cast<const Stretch *>(data + 1);
        const uint16_t *pixels = data + 1 + data[0] * 3;
        for (const Stretch *const last = stretch + data[0]; stretch < last; stretch++) {
            const uint16_t *const of = pixels;
            const bool through = stretch->words & kThrough;
            if (!through)
                pixels += stretch->words;
            const int first = stretch->from + by, from = std::max(first, at), end = std::min<int>(stretch->to + by, kWidth);
            if (from >= end)
                continue;
            if (from > at)
                put_background(to, back, at, from);
            if (through)
                put_glass(to, back, from, end, stretch->words & ~kThrough, y);
            else
                put_packed(to + first, of, from - first, end - first);
            at = end;
        }
        return at;
    } else if (!picture.full) {
        return at;
    } else if (lines) {
        count = lines[y].count;
        part = lines[y].part;
    }
    for (int i = 0; i < count; i++) {
        const int first = part[i].from, last = part[i].to;
        const uint16_t *const of = picture.full + y * kWidth + first;
        const int from = std::max(first + by, at), end = std::min<int>(last + by, kWidth);
        if (from >= end)
            continue;
        if (from > at)
            put_background(to, back, at, from);
        if (part[i].glass)
            put_glass(to, back, from, end, part[i].glass, y);
        else
            std::memcpy(to + from, of + (from - by - first), (end - from) * 2);
        at = end;
    }
    return at;
}

/* The LCD's clock and the pauses around each line and picture. */
static constexpr esp_lcd_rgb_timing_t kTiming = {
    .pclk_hz = 12 * 1000 * 1000,   // 45.6 pictures a second: 56 (16 MHz) leave the PSRAM too little for all else
    .h_res = kWidth,
    .v_res = kHeight,
    .hsync_pulse_width = 8,
    .hsync_back_porch = 20,        // the vendor's 50 and 20 below: 42.3 a second, a dark background flickered
    .hsync_front_porch = 10,
    .vsync_pulse_width = 8,
    .vsync_back_porch = 10,
    .vsync_front_porch = 10,
    .flags = {
        .hsync_idle_low = 0,
        .vsync_idle_low = 0,
        .de_idle_high = 0,
        .pclk_active_neg = 0,
        .pclk_idle_high = 0,
    },
};

/* The driver sends two buffers of kBounceLines in turn and asks for the next lines as one is through. Kept from it for
   longer (interrupts off while the Wi-Fi starts, the flash being written) it misses some of these and goes on with the
   lines after the last, too high up from there to the picture's end: it shook. How late it asks tells how many. */
static constexpr int64_t kLineNs = 1000000000LL * (kTiming.h_res + kTiming.hsync_pulse_width + kTiming.hsync_back_porch +
                                                   kTiming.hsync_front_porch) / kTiming.pclk_hz;
static constexpr int64_t kPictureNs = kLineNs * (kTiming.v_res + kTiming.vsync_pulse_width + kTiming.vsync_back_porch +
                                                 kTiming.vsync_front_porch);
static std::atomic<int> s_late_count{0}, s_late_us{0}, s_late_line{0};   // for the log

static bool s_lcd_anew = false;   // it was stopped and starts with line 0

// How many lines further down than the driver thinks it is.
static IRAM_ATTR int lines_missed(int line) {
    static int64_t begin = 0;   // when it would have asked for line 0, were there no pause between the pictures
    static int late_line = 0;   // the last one asked for late: a gap counts once
    const int64_t now = esp_timer_get_time() * 1000, since = now - line * kLineNs;
    if (line < 2 * kBounceLines)
        return 0;   // before the picture begins
    if (line == 2 * kBounceLines) {
        const int64_t due = begin + kPictureNs;
        begin = !s_lcd_anew && since > due + 5000 && since < due + kPictureNs / 2 ? due + 5000 : since;   // the first one may be late too
        late_line = 0;
        s_lcd_anew = false;
    }
    const int missed = static_cast<int>((since - begin) / (kLineNs * kBounceLines));
    if (missed <= 0)
        return 0;
    if (late_line == 0) {
        late_line = line;
        if (const int us = static_cast<int>((since - begin) / 1000); us > s_late_us.load(std::memory_order_relaxed)) {
            s_late_us.store(us, std::memory_order_relaxed);
            s_late_line.store(line, std::memory_order_relaxed);
        }
        s_late_count.fetch_add(1, std::memory_order_relaxed);
    }
    return (missed & ~1) * kBounceLines;   // an odd one: the buffer is the one being sent, its lines are these
}

// `count` lines from `y` on, as they are to be seen.
static void compose(uint16_t *to, const Shown &w, int y, int count) {
    const int stands = w.seen ? s_moving_lines.load(std::memory_order_relaxed) : kHeight;
    for (const int end = y + count; y < end; y++, to += kWidth) {
        if (y >= stands) {
            std::memcpy(to, w.seen + y * kWidth, kWidth * sizeof(uint16_t));
            continue;
        }
        const uint16_t *const back = s_background_known ? s_background + y * kWidth : nullptr;
        int at = 0;
        if (y < w.stands) {
            at = put_parts(to, back, at, w.head, w.head_lines, y, 0);
        } else {
            if (w.at < 0)   // from left to right
                at = put_parts(to, back, at, w.coming, w.coming_lines, y, -kWidth - w.at);
            at = put_parts(to, back, at, w.front, w.front_lines, y, -w.at);
            if (w.at > 0)
                at = put_parts(to, back, at, w.coming, w.coming_lines, y, kWidth - w.at);
        }
        if (at < kWidth)
            put_background(to, back, at, kWidth);
    }
}

/* A picture is put together strip by strip in the internal memory, and DMA takes each to the PSRAM while the next one is
   made: written there by the CPU it took 27 ms, longer than the LCD takes to show one. */
static struct OnTheWay {
    static constexpr int kLines = 8, kParts = 2;   // a descriptor takes up to 4095 bytes
    static constexpr size_t kBytes = kLines * kWidth * sizeof(uint16_t);
    uint16_t *strip[2] = {};
    dma_descriptor_t *from[2] = {}, *to = nullptr;
    gdma_channel_handle_t out = nullptr, in = nullptr;
    bool running = false;

    bool begin() {
        const auto room = [](size_t bytes) { return heap_caps_aligned_calloc(64, 1, bytes, MALLOC_CAP_INTERNAL | MALLOC_CAP_DMA); };
        auto *const all = static_cast<dma_descriptor_t *>(room(3 * kParts * sizeof(dma_descriptor_t)));
        for (uint16_t *&s : strip)
            s = static_cast<uint16_t *>(room(kBytes));
        gdma_channel_alloc_config_t channel{};
        if (!all || !strip[0] || !strip[1] || gdma_new_ahb_channel(&channel, &out, &in) != ESP_OK)
            return false;
        uint32_t free = 0;
        gdma_get_free_m2m_trig_id_mask(out, &free);
        gdma_trigger_t trigger = GDMA_MAKE_TRIGGER(GDMA_TRIG_PERIPH_M2M, 0);
        trigger.instance_id = __builtin_ctz(free);
        gdma_strategy_config_t strategy{};   // the same descriptors again and again
        gdma_transfer_config_t transfer{};
        transfer.max_data_burst_size = 64;
        transfer.access_ext_mem = true;
        for (const gdma_channel_handle_t c : {in, out})
            if (gdma_connect(c, trigger) != ESP_OK || gdma_apply_strategy(c, &strategy) != ESP_OK || gdma_config_transfer(c, &transfer) != ESP_OK)
                return false;
        from[0] = all, from[1] = all + kParts, to = all + 2 * kParts;
        for (dma_descriptor_t *const chain : {from[0], from[1], to})
            for (int i = 0; i < kParts; i++) {
                chain[i].dw0.size = chain[i].dw0.length = kBytes / kParts;
                chain[i].dw0.suc_eof = chain != to && i == kParts - 1;
                chain[i].next = i + 1 < kParts ? &chain[i + 1] : nullptr;
                if (chain != to)
                    chain[i].buffer = reinterpret_cast<uint8_t *>(strip[chain == from[1]]) + i * kBytes / kParts;
            }
        return true;
    }

    void wait() {   // it is quicker than the next strip is made: hardly ever
        while (running && reinterpret_cast<volatile dma_descriptor_t &>(to[kParts - 1]).dw0.owner == DMA_DESCRIPTOR_BUFFER_OWNER_DMA) {
        }
        running = false;
    }

    void send(int which, uint16_t *dest) {
        wait();
        for (int i = 0; i < kParts; i++) {
            to[i].buffer = reinterpret_cast<uint8_t *>(dest) + i * kBytes / kParts;
            to[i].dw0.owner = DMA_DESCRIPTOR_BUFFER_OWNER_DMA;
            from[which][i].dw0.owner = DMA_DESCRIPTOR_BUFFER_OWNER_DMA;
        }
        gdma_start(in, reinterpret_cast<intptr_t>(to));
        gdma_start(out, reinterpret_cast<intptr_t>(from[which]));
        running = true;
    }
} s_way;

static std::atomic<bool> s_out{false};    // a restart: only black from here on, nothing out of the PSRAM (light_out)
static std::atomic<bool> s_done{false};   // ... and nothing put together any more

static void compose_all(uint16_t *to, const Shown &w) {
    for (int y = 0, i = 0; y < kHeight && !s_out; y += s_way.kLines, i ^= 1) {
        compose(s_way.strip[i], w, y, s_way.kLines);
        s_way.send(i, to + y * kWidth);
    }
    s_way.wait();
    esp_cache_msync(to, kFramebufferBytes, ESP_CACHE_MSYNC_FLAG_DIR_M2C);   // the CPU has the picture before in its cache
}

/* As each picture begins: where everything is in the next one, and that one put together where it is not LVGL's. */
static void compose_task(void *) {
    struct Made {
        const void *front = nullptr, *coming = nullptr, *seen = nullptr, *head = nullptr;
        int at = 0, stands = 0, top = 0;
        bool operator==(const Made &) const = default;
    } made;
    for (;;) {
        xSemaphoreTake(s_turn, pdMS_TO_TICKS(200));
        if (s_out) {
            s_done = true;
            vTaskSuspend(nullptr);
        }
        if (s_on.load() != s_ready.load())
            continue;   // the one before is still to come: the other may be on show
        if (next_picture())
            xSemaphoreGive(s_shown);
        portENTER_CRITICAL(&s_show_lock);
        const Shown now = s_show;
        s_composing[0] = now.head.packed;
        s_composing[1] = now.coming.packed;
        s_composing[2] = now.front.packed;
        portEXIT_CRITICAL(&s_show_lock);
        if (now.at == 0 && now.front.full) {
            made = {};
            s_ready.store(now.front.full);
            continue;
        }
        const auto id = [](const View &v) { return v.packed ? static_cast<const void *>(v.packed) : v.full; };
        const Made next{id(now.front), id(now.coming), now.seen, id(now.head), now.at, s_moving_lines.load(), now.stands};
        if (next == made)
            continue;   // on show already
        uint16_t *const to = s_composed[s_on.load() == s_composed[0] ? 1 : 0];
        compose_all(to, now);
        made = next;
        s_ready.store(to);
    }
}

// The driver asks for the next lines, in its interrupt.
static uint16_t *s_bounce[2] = {};   // the driver's two buffers

static IRAM_ATTR bool fill_bounce(esp_lcd_panel_handle_t, void *buffer, int pos_px, int len_bytes, void *) {
    if (buffer != s_bounce[0])
        s_bounce[1] = s_bounce[0], s_bounce[0] = static_cast<uint16_t *>(buffer);
    if (s_out.load(std::memory_order_relaxed)) {
        std::memset(buffer, 0, len_bytes);
        return false;
    }
    BaseType_t woken = pdFALSE;
    if (pos_px == 0) {
        s_on.store(s_ready.load());
        portENTER_CRITICAL_ISR(&s_dots_lock);
        s_dots_shown = s_dots_next;
        s_ring_shown = s_ring_next;
        portEXIT_CRITICAL_ISR(&s_dots_lock);
        xSemaphoreGiveFromISR(s_turn, &woken);
    }
    pos_px += lines_missed(pos_px / kWidth) * kWidth;
    if (pos_px >= kWidth * kHeight)
        return woken == pdTRUE;
    const uint16_t *const full = s_on.load();
    std::memcpy(buffer, full + pos_px, len_bytes);
    put_dots(static_cast<uint16_t *>(buffer), pos_px / kWidth, kBounceLines);
    put_ring(static_cast<uint16_t *>(buffer), pos_px / kWidth, kBounceLines);
    // the lines after these into the cache already, as the driver does with frame buffers of its own
    const int ahead = (pos_px + len_bytes / 2) % (kWidth * kHeight);
    Cache_Start_DCache_Preload(reinterpret_cast<uint32_t>(full + ahead), len_bytes, 0);
    return woken == pdTRUE;
}

static bool init_pictures() {
    for (uint16_t *&fb : s_panel_fbs) {
        fb = static_cast<uint16_t *>(heap_caps_aligned_calloc(64, 1, kFramebufferBytes, MALLOC_CAP_SPIRAM));
        if (!fb) {
            ESP_LOGE(TAG, "No memory for the display's pictures");
            return false;
        }
    }
    for (uint16_t *&picture : s_composed) {
        picture = static_cast<uint16_t *>(heap_caps_aligned_calloc(64, 1, kFramebufferBytes, MALLOC_CAP_SPIRAM));
        if (!picture) {
            ESP_LOGE(TAG, "No memory for the pages on their way");
            return false;
        }
    }
    init_dots();
    s_shown = xSemaphoreCreateBinary();
    s_turn = xSemaphoreCreateBinary();
    s_show.front.full = s_show.seen = s_panel_fbs[1];   // LVGL draws in the first one first
    s_next = s_show.seen;
    s_ready = s_on = s_show.seen;
    return s_shown && s_turn && s_way.begin() && xTaskCreatePinnedToCore(compose_task, "s3_compose", 3072, nullptr, 7, nullptr, 1) == pdPASS;
}

static bool init_rgb_panel() {
    ESP_LOGI(TAG, "Initializing RGB panel...");

    if (!init_pictures())
        return false;

    esp_lcd_rgb_panel_config_t rgb_config = {
        .clk_src = LCD_CLK_SRC_DEFAULT,
        .timings = kTiming,
        .data_width = 16,
        .in_color_format = LCD_COLOR_FMT_RGB565,
        .out_color_format = LCD_COLOR_FMT_RGB565,
        .num_fbs = 0,
        .bounce_buffer_size_px = kBounceLines * kWidth,
        .dma_burst_size = 64,
        .hsync_gpio_num = board::PIN_LCD_HSYNC,
        .vsync_gpio_num = board::PIN_LCD_VSYNC,
        .de_gpio_num = board::PIN_LCD_DE,
        .pclk_gpio_num = board::PIN_LCD_PCLK,
        .disp_gpio_num = GPIO_NUM_NC,
        // Little-endian / useBigEndian=false pin map: B0..B4, G0..G5, R0..R4.
        .data_gpio_nums = {
            board::PIN_LCD_B0, board::PIN_LCD_B1, board::PIN_LCD_B2,
            board::PIN_LCD_B3, board::PIN_LCD_B4,
            board::PIN_LCD_G0, board::PIN_LCD_G1, board::PIN_LCD_G2,
            board::PIN_LCD_G3, board::PIN_LCD_G4, board::PIN_LCD_G5,
            board::PIN_LCD_R0, board::PIN_LCD_R1, board::PIN_LCD_R2,
            board::PIN_LCD_R3, board::PIN_LCD_R4,
        },
        .flags = {
            .disp_active_low = 1,
            .refresh_on_demand = 0,
            .fb_in_psram = 0,
            .double_fb = 0,
            .no_fb = 1,   // fill_bounce has them
            .bb_invalidate_cache = 0,
        },
    };

    esp_err_t ret = esp_lcd_new_rgb_panel(&rgb_config, &s_rgb_panel_handle);
    if (ret != ESP_OK) {
        ESP_LOGE(TAG, "Failed to create RGB panel: %s", esp_err_to_name(ret));
        return false;
    }

    esp_lcd_rgb_panel_event_callbacks_t callbacks = {};
    callbacks.on_bounce_empty = fill_bounce;
    ret = esp_lcd_rgb_panel_register_event_callbacks(s_rgb_panel_handle, &callbacks, nullptr);
    if (ret != ESP_OK) {
        ESP_LOGE(TAG, "Failed to register the RGB panel's callback: %s", esp_err_to_name(ret));
        return false;
    }

    ret = esp_lcd_panel_reset(s_rgb_panel_handle);
    if (ret != ESP_OK) {
        ESP_LOGE(TAG, "Failed to reset RGB panel: %s", esp_err_to_name(ret));
        return false;
    }
    ret = esp_lcd_panel_init(s_rgb_panel_handle);
    if (ret != ESP_OK) {
        ESP_LOGE(TAG, "Failed to init RGB panel: %s", esp_err_to_name(ret));
        return false;
    }

    s_lcd_mutex = xSemaphoreCreateMutex();
    ESP_LOGI(TAG, "RGB panel initialized successfully, FB=%p bytes=%u",
             static_cast<void *>(s_panel_fbs[0]), static_cast<unsigned>(kFramebufferBytes));
    return true;
}

/* While a sector of the flash is erased (26 ms, with every configuration saved) neither the PSRAM nor the code can be
   read, and the LCD would go on with the lines it has, over and over. So it stops after a whole picture, which the
   glass keeps that long, and starts anew afterwards. */
static std::atomic<bool> s_still{false};   // a picture of its own on show (display_still)
static std::atomic<int> s_erased{0};       // meanwhile: percent of what is to be erased

static bool lcd_stop() {
    if (s_still || !s_lcd_mutex || xTaskGetSchedulerState() != taskSCHEDULER_RUNNING || xPortInIsrContext())
        return false;
    xSemaphoreTake(s_lcd_mutex, portMAX_DELAY);
    LCD_CAM.lc_dma_int_clr.lcd_trans_done_int_clr = 1;
    LCD_CAM.lcd_misc.lcd_next_frame_en = 0;
    LCD_CAM.lcd_user.lcd_update = 1;
    for (int ms = 0; ms < 40; ms++) {   // a picture takes 24
        if (LCD_CAM.lc_dma_int_raw.lcd_trans_done_int_raw)
            return true;
        vTaskDelay(pdMS_TO_TICKS(1));
    }
    // now and then it goes on all the same, and does so each time from then on: stopped where it is
    LCD_CAM.lcd_user.lcd_start = 0;
    LCD_CAM.lcd_user.lcd_update = 1;
    return true;
}

static void lcd_go_on() {
    s_lcd_anew = true;
    esp_lcd_panel_init(s_rgb_panel_handle);
    xSemaphoreGive(s_lcd_mutex);
}

/* A firmware's upload erases and writes the flash for a minute. For that long the LCD gets a picture the DMA repeats by
   itself, without an interrupt and out of the internal memory: nothing of it waits for the flash. Room for it is what
   else fills the LCD, which has nothing to do meanwhile: the bounce buffers and the strips (46 KB). That is enough for
   a simple one: of each line only what is not background, lines that are the same once. */
static struct Still {
    dma_descriptor_t *chain = nullptr;
    int channel = -1;              // of the DMA, the LCD's
    uint16_t *bar = nullptr;       // the line all of the bar's are
    uint32_t dma_ints = 0;

    bool build(const uint16_t *picture, int bar_y) {
        struct Room {
            uint16_t *at, *end;
        } rooms[] = {{s_bounce[0], s_bounce[0] + kBounceLines * kWidth}, {s_bounce[1], s_bounce[1] + kBounceLines * kWidth},
                     {s_way.strip[0], s_way.strip[0] + s_way.kLines * kWidth}, {s_way.strip[1], s_way.strip[1] + s_way.kLines * kWidth}};
        const auto take = [&](int pixels) -> uint16_t * {
            for (Room &r : rooms)
                if (r.end - r.at >= pixels)
                    return std::exchange(r.at, r.at + pixels);
            return nullptr;
        };
        struct Line {
            int from, to;   // what is not background, even ones: whole words for the DMA
        };
        const uint16_t back = picture[0];
        const auto look = [&](int y) {
            const uint16_t *const line = picture + y * kWidth;
            int from = 0, to = kWidth;
            while (from < to && line[from] == back)
                from++;
            while (to > from && line[to - 1] == back)
                to--;
            return from == to ? Line{0, 0} : Line{from & ~1, (to + 1) & ~1};
        };
        int count = 0;
        for (int y = 0; y < kHeight; y++) {
            const Line l = look(y);
            count += l.to == 0 ? 1 : 1 + (l.from > 0) + (l.to < kWidth);
        }
        uint16_t *const empty = take(kWidth);
        chain = static_cast<dma_descriptor_t *>(heap_caps_aligned_calloc(4, count, sizeof(dma_descriptor_t), MALLOC_CAP_INTERNAL | MALLOC_CAP_DMA));
        if (!empty || !chain)
            return false;
        std::fill_n(empty, kWidth, back);
        int i = 0;
        const auto add = [&](uint16_t *pixels, int many) {
            dma_descriptor_t &d = chain[i++];
            d.dw0.size = d.dw0.length = many * sizeof(uint16_t);
            d.dw0.owner = DMA_DESCRIPTOR_BUFFER_OWNER_DMA;
            d.buffer = pixels;
            d.next = &chain[i % count];
        };
        Line last{0, 0};
        uint16_t *kept = nullptr;
        for (int y = 0; y < kHeight; y++) {
            const Line l = look(y);
            if (l.to == 0) {
                add(empty, kWidth);
                continue;
            }
            const uint16_t *const from = picture + y * kWidth + l.from;
            const size_t bytes = (l.to - l.from) * sizeof(uint16_t);
            if (!kept || l.from != last.from || l.to != last.to || std::memcmp(kept, from, bytes) != 0) {
                if (!(kept = take(l.to - l.from)))
                    return false;
                std::memcpy(kept, from, bytes);
                last = l;
            }
            if (y == bar_y)
                bar = kept;
            if (l.from > 0)
                add(empty, l.from);
            add(kept, l.to - l.from);
            if (l.to < kWidth)
                add(empty, kWidth - l.to);
        }
        size_t left = 0;
        for (const Room &r : rooms)
            left += (r.end - r.at) * sizeof(uint16_t);
        ESP_LOGI(TAG, "Still picture on show: %d parts, room left %u bytes", count, static_cast<unsigned>(left));
        return true;
    }

    // As the driver starts it (lcd_rgb_panel_start_transmission), with a chain of ours.
    void start() {
        lcd_ll_reset(&LCD_CAM);
        lcd_ll_fifo_reset(&LCD_CAM);
        gdma_ll_tx_reset_channel(&GDMA, channel);
        gdma_ll_tx_set_desc_addr(&GDMA, channel, reinterpret_cast<intptr_t>(chain));
        gdma_ll_tx_start(&GDMA, channel);
        esp_rom_delay_us(1);
        lcd_ll_start(&LCD_CAM);
    }
} s_stays;

bool display_still(int bar_y) {
    for (int i = 0; i < GDMA_LL_PAIRS_PER_INST && s_stays.channel < 0; i++)
        if (GDMA.channel[i].out.peri_sel.sel == SOC_GDMA_TRIG_PERIPH_LCD0)
            s_stays.channel = i;
    if (s_still || s_stays.channel < 0 || !s_bounce[1] || !s_lcd_mutex)
        return false;
    xSemaphoreTake(s_lcd_mutex, portMAX_DELAY);
    LCD_CAM.lc_dma_int_ena.val &= ~LCD_LL_EVENT_RGB;
    s_stays.dma_ints = GDMA.channel[s_stays.channel].out.int_ena.val;
    gdma_ll_tx_enable_interrupt(&GDMA, s_stays.channel, UINT32_MAX, false);
    vTaskDelay(1);   // one of them under way on the other core
    lcd_ll_stop(&LCD_CAM);
    gdma_ll_tx_stop(&GDMA, s_stays.channel);
    s_erased = 0;
    s_still = true;
    const bool built = s_stays.build(s_next.load(), bar_y);
    if (built)
        s_stays.start();
    xSemaphoreGive(s_lcd_mutex);
    if (!built) {
        ESP_LOGW(TAG, "No room for a still picture");
        display_still_end();
    }
    return built;
}

int display_still_erased() { return s_erased; }

void display_still_bar(int from, int to, uint16_t colour) {
    if (s_still && s_stays.bar)
        std::fill(s_stays.bar + from, s_stays.bar + to, colour);
}

void display_still_end() {
    if (!s_still)
        return;
    xSemaphoreTake(s_lcd_mutex, portMAX_DELAY);
    lcd_ll_stop(&LCD_CAM);
    gdma_ll_tx_stop(&GDMA, s_stays.channel);
    s_stays.bar = nullptr;
    s_lcd_anew = true;
    lcd_ll_clear_interrupt_status(&LCD_CAM, UINT32_MAX);
    gdma_ll_tx_clear_interrupt_status(&GDMA, s_stays.channel, UINT32_MAX);
    gdma_ll_tx_enable_interrupt(&GDMA, s_stays.channel, s_stays.dma_ints, true);
    LCD_CAM.lc_dma_int_ena.val |= LCD_LL_EVENT_RGB;
    s_still = false;
    esp_lcd_panel_init(s_rgb_panel_handle);
    heap_caps_free(std::exchange(s_stays.chain, nullptr));
    xSemaphoreGive(s_lcd_mutex);
}

// LVGL has drawn: at the last part of a picture it goes on show. Returns when LVGL may draw in the other one.
static void show_picture(lv_display_t *display, const lv_area_t *, uint8_t *pixels) {
    const auto *picture = reinterpret_cast<const uint16_t *>(pixels);
    if (lv_display_flush_is_last(display) && picture != s_next.load()) {
        xSemaphoreTake(s_shown, 0);
        s_next_from.store(s_page_drawing ? s_page_from : 0, std::memory_order_relaxed);
        s_next_id.store(s_page_id, std::memory_order_relaxed);
        forget_parts(picture);
        Panes &panes = s_panes[picture == s_panel_fbs[0] ? 0 : 1];
        panes.count = 0;
        find_panes(panes, lv_display_get_screen_active(display));
        find_panes(panes, lv_display_get_layer_top(display));
        if (s_show.way != Way::Still || s_page_from != 0)   // it moves at once
            find_parts(picture);
        s_page_drawing = false;
        s_next.store(picture, std::memory_order_release);
        if (xSemaphoreTake(s_shown, pdMS_TO_TICKS(2000)) != pdTRUE)
            ESP_LOGE(TAG, "The LCD does not take a new picture");
    }
    lv_display_flush_ready(display);
}

static bool init_lvgl_display() {
    const lvgl_port_cfg_t lvgl_config = ESP_LVGL_PORT_INIT_CONFIG();
    esp_err_t ret = lvgl_port_init(&lvgl_config);
    if (ret != ESP_OK) {
        ESP_LOGE(TAG, "Failed to initialize LVGL port: %s", esp_err_to_name(ret));
        return false;
    }

    if (!lvgl_port_lock(0)) {
        ESP_LOGE(TAG, "Failed to lock LVGL while preparing the display screen");
        return false;
    }
    // LVGL draws in the picture not on show; once it is finished they change places between two pictures of the LCD
    s_lvgl_display = lv_display_create(kWidth, kHeight);
    if (!s_lvgl_display) {
        ESP_LOGE(TAG, "Failed to create the LVGL display");
        lvgl_port_unlock();
        return false;
    }
    lv_display_set_color_format(s_lvgl_display, LV_COLOR_FORMAT_RGB565);
    lv_display_set_buffers(s_lvgl_display, s_panel_fbs[0], s_panel_fbs[1], kFramebufferBytes,
                           LV_DISPLAY_RENDER_MODE_DIRECT);
    lv_display_set_flush_cb(s_lvgl_display, show_picture);
    lv_display_set_theme(s_lvgl_display, nullptr);   // each object is styled as it is made
    lv_obj_t *screen = lv_display_get_screen_active(s_lvgl_display);
    // nothing scrolls: else LVGL works out the scroll bars anew for each object it places, over all the others
    lv_obj_remove_flag(screen, LV_OBJ_FLAG_SCROLLABLE);
    lv_obj_set_scrollbar_mode(screen, LV_SCROLLBAR_MODE_OFF);
    lv_obj_set_style_pad_all(screen, 0, 0);
    lv_obj_set_style_border_width(screen, 0, 0);
    lv_obj_set_style_bg_color(screen, lv_color_black(), 0);
    lv_obj_set_style_bg_opa(screen, LV_OPA_COVER, 0);
    lvgl_port_unlock();

    return true;
}

// Initialize the ST7701S panel and RGB interface (reference bring-up order).
static bool init_st7701_panel() {
    ESP_LOGI(TAG, "Initializing ST7701S (9-bit SWSPI Type9 sequence)...");
    if (!init_control_bus_pins()) {
        ESP_LOGE(TAG, "ST7701S control bus pin init failed");
        return false;
    }
    if (!soft_reset_panel()) {
        ESP_LOGE(TAG, "ST7701S soft reset failed");
        return false;
    }
    if (!replay_type9_ops()) {
        ESP_LOGE(TAG, "ST7701S Type9 replay failed");
        return false;
    }
    ESP_LOGI(TAG, "ST7701S Type9 sequence sent");

    // its interrupt comes to the core that sets it up: not the Wi-Fi's, which keeps it waiting at times
    struct Setup {
        TaskHandle_t asks;
        bool ok;
    } setup{xTaskGetCurrentTaskHandle(), false};
    if (xTaskCreatePinnedToCore([](void *arg) {
            auto *const s = static_cast<Setup *>(arg);
            s->ok = init_rgb_panel();
            xTaskNotifyGive(s->asks);
            vTaskDelete(nullptr);
        }, "s3_lcd", 4096, &setup, 5, nullptr, 1) != pdPASS)
        return false;
    ulTaskNotifyTake(pdTRUE, portMAX_DELAY);
    if (!setup.ok) {
        return false;
    }
    if (!fill_rgb565(0x0000)) {
        ESP_LOGE(TAG, "Initial framebuffer clear failed");
        return false;
    }
    ESP_LOGI(TAG, "ST7701S panel ready (framebuffer cleared to black)");
    return true;
}

/* The backlight is dimmed as often as the display draws a line (23.2 kHz): above what one hears, where the board
   whistled at 5 kHz -- and in step with the lines, as at 25 kHz it hummed: the difference of the two, 3 kHz. */
constexpr int kLineClocks = kTiming.h_res + kTiming.hsync_pulse_width + kTiming.hsync_back_porch + kTiming.hsync_front_porch;
constexpr int kPictureLines = kTiming.v_res + kTiming.vsync_pulse_width + kTiming.vsync_back_porch + kTiming.vsync_front_porch;
constexpr uint32_t kLinesPerSecond = kTiming.pclk_hz / kLineClocks;
static_assert(kLinesPerSecond >= 20000, "the backlight would be heard");
constexpr uint32_t kFullLight = 1024;   // of 10 bits: always on, 1023 would switch it off for a moment each time

/* A restart, whoever asks for it: the light out first and its pin held so through the reset, until init_backlight has
   a picture to show -- the display without its signal showed a white line. And no more lines out of the PSRAM: a
   preload into the cache under way as the restart switches that off hung it, every second to fifth time, until the
   watchdog came (which counted as a crash). */
static void light_out() {
    ledc_stop(LEDC_LOW_SPEED_MODE, LEDC_CHANNEL_0, 0);
    s_out = true;
    if (s_turn)
        xSemaphoreGive(s_turn);
    for (int i = 0; i < 50 && !s_done; i++)   // a picture being put together: some lines more
        esp_rom_delay_us(1000);
    esp_rom_delay_us(2000);   // what is under way done
    gpio_hold_en(board::PIN_LCD_BACKLIGHT);
}

// Initialize backlight
static bool init_backlight() {
    ESP_LOGI(TAG, "Initializing backlight...");

    // Configure backlight GPIO
    gpio_config_t io_conf = {
        .pin_bit_mask = (1ULL << board::PIN_LCD_BACKLIGHT),
        .mode = GPIO_MODE_OUTPUT,
        .pull_up_en = GPIO_PULLUP_DISABLE,
        .pull_down_en = GPIO_PULLDOWN_DISABLE,
        .intr_type = GPIO_INTR_DISABLE,
    };
    gpio_config(&io_conf);

    // Set up LEDC for PWM control
    ledc_timer_config_t timer_conf = {
        .speed_mode = LEDC_LOW_SPEED_MODE,
        .duty_resolution = LEDC_TIMER_10_BIT,
        .timer_num = LEDC_TIMER_0,
        .freq_hz = kLinesPerSecond,
        .clk_cfg = LEDC_AUTO_CLK,
    };
    ledc_timer_config(&timer_conf);

    ledc_channel_config_t channel_conf = {
        .gpio_num = board::PIN_LCD_BACKLIGHT,
        .speed_mode = LEDC_LOW_SPEED_MODE,
        .channel = LEDC_CHANNEL_0,
        .intr_type = LEDC_INTR_DISABLE,
        .timer_sel = LEDC_TIMER_0,
        .duty = kFullLight,
        .hpoint = 0,
    };
    ledc_channel_config(&channel_conf);
    gpio_hold_dis(board::PIN_LCD_BACKLIGHT);   // light_out before the restart
    esp_register_shutdown_handler(light_out);

    ESP_LOGI(TAG, "Backlight initialized");
    return true;
}

// Calculate GT911 config checksum (sum of bytes, then 2's complement)
static uint8_t calculate_gt911_checksum(const uint8_t *config, size_t size) {
    uint8_t checksum = 0;
    for (size_t i = 0; i < size; ++i) {
        checksum += config[i];
    }
    return (~checksum + 1) & 0xFF;  // 2's complement
}

// What the touch chip said as the panel started (display_screen_info)
static std::atomic<bool> s_touch_answered{false};
static std::atomic<unsigned> s_touch_firmware{0};

// Initialize GT911 touch via I2C (new ESP-IDF v5 API) - matching Yoradio_lvgl approach
static bool init_touch() {
    ESP_LOGI(TAG, "Initializing GT911 touch...");

    // I2C master bus configuration
    i2c_master_bus_config_t i2c_bus_config = {
        .i2c_port = I2C_NUM_0,
        .sda_io_num = board::PIN_TOUCH_SDA,
        .scl_io_num = board::PIN_TOUCH_SCL,
        .clk_source = I2C_CLK_SRC_DEFAULT,
        .glitch_ignore_cnt = 7,
        .flags = {
            .enable_internal_pullup = true,
        },
    };
    esp_err_t ret = i2c_new_master_bus(&i2c_bus_config, &s_i2c_bus_handle);
    if (ret != ESP_OK) {
        ESP_LOGE(TAG, "Failed to create I2C master bus: %s", esp_err_to_name(ret));
        return false;
    }

    // GT911 device configuration
    i2c_device_config_t dev_config = {
        .dev_addr_length = I2C_ADDR_BIT_LEN_7,
        .device_address = 0x5D,  // GT911 default address (7-bit)
        .scl_speed_hz = 400000,
    };
    ret = i2c_master_bus_add_device(s_i2c_bus_handle, &dev_config, &s_touch_dev_handle);
    if (ret != ESP_OK) {
        ESP_LOGE(TAG, "Failed to add GT911 device at 0x5D: %s", esp_err_to_name(ret));
        // Try alternate address 0x14
        dev_config.device_address = 0x14;
        ret = i2c_master_bus_add_device(s_i2c_bus_handle, &dev_config, &s_touch_dev_handle);
        if (ret != ESP_OK) {
            ESP_LOGE(TAG, "Failed to add GT911 device at 0x14: %s", esp_err_to_name(ret));
            return false;
        }
        ESP_LOGI(TAG, "GT911 found at alternate address 0x14");
    }

    // Read product ID and firmware version to verify communication
    uint8_t pid_addr[2] = {0x81, 0x40};  // Product ID register
    uint8_t pid_data[4] = {0};
    ret = i2c_master_transmit(s_touch_dev_handle, pid_addr, 2, pdMS_TO_TICKS(50));
    if (ret == ESP_OK) {
        ret = i2c_master_receive(s_touch_dev_handle, pid_data, 4, pdMS_TO_TICKS(50));
        if (ret == ESP_OK) {
            ESP_LOGI(TAG, "GT911 Product ID: %.4s", reinterpret_cast<const char *>(pid_data));   // "911" and a zero
            s_touch_answered = true;
        }
    }
    uint8_t fw_addr[2] = {0x81, 0x44};  // Firmware version register
    uint8_t fw_data[2] = {0};
    ret = i2c_master_transmit(s_touch_dev_handle, fw_addr, 2, pdMS_TO_TICKS(50));
    if (ret == ESP_OK) {
        ret = i2c_master_receive(s_touch_dev_handle, fw_data, 2, pdMS_TO_TICKS(50));
        if (ret == ESP_OK) {
            s_touch_firmware = fw_data[1] << 8 | fw_data[0];   // the low byte first
            ESP_LOGI(TAG, "GT911 Firmware version: 0x%04X", static_cast<unsigned>(s_touch_firmware));
        }
    }

    // GT911 initialization - matching Yoradio_lvgl approach:
    // 1. Read existing config (185 bytes from 0x8047 to 0x80FF)
    // 2. Modify only resolution bytes (0x8048-0x804B)
    // 3. Write checksum (0x80FF) and config_fresh (0x8100) separately
    ESP_LOGI(TAG, "Reading existing GT911 config...");

    uint8_t config[GT911_CONFIG_SIZE];  // 185 bytes
    uint8_t read_addr[2] = {0x80, 0x47};
    ret = i2c_master_transmit(s_touch_dev_handle, read_addr, 2, pdMS_TO_TICKS(100));
    if (ret != ESP_OK) {
        ESP_LOGE(TAG, "Failed to set config read address: %s", esp_err_to_name(ret));
        return false;
    }
    ret = i2c_master_receive(s_touch_dev_handle, config, GT911_CONFIG_SIZE, pdMS_TO_TICKS(100));
    if (ret != ESP_OK) {
        ESP_LOGE(TAG, "Failed to read GT911 config: %s", esp_err_to_name(ret));
        return false;
    }

    // Log original resolution
    uint16_t orig_x = config[GT911_X_OUTPUT_MAX_LOW - GT911_CONFIG_START] |
                      (config[GT911_X_OUTPUT_MAX_HIGH - GT911_CONFIG_START] << 8);
    uint16_t orig_y = config[GT911_Y_OUTPUT_MAX_LOW - GT911_CONFIG_START] |
                      (config[GT911_Y_OUTPUT_MAX_HIGH - GT911_CONFIG_START] << 8);
    ESP_LOGI(TAG, "GT911 original config: x_res=%u, y_res=%u, touch_num=%u, version=%u",
             orig_x, orig_y, config[GT911_TOUCH_NUMBER - GT911_CONFIG_START],
             config[GT911_CONFIG_VERSION - GT911_CONFIG_START]);

    // Set resolution to 480x480 (matching panel)
    config[GT911_X_OUTPUT_MAX_LOW - GT911_CONFIG_START] = 0xE0;   // 480 low byte
    config[GT911_X_OUTPUT_MAX_HIGH - GT911_CONFIG_START] = 0x01;  // 480 high byte
    config[GT911_Y_OUTPUT_MAX_LOW - GT911_CONFIG_START] = 0xE0;   // 480 low byte
    config[GT911_Y_OUTPUT_MAX_HIGH - GT911_CONFIG_START] = 0x01;  // 480 high byte
    config[GT911_TOUCH_NUMBER - GT911_CONFIG_START] = 5;          // 5 touch points

    // Calculate and write checksum (at 0x80FF)
    uint8_t checksum = calculate_gt911_checksum(config, GT911_CONFIG_SIZE);
    uint8_t chksum_write[3] = {0x80, 0xFF, checksum};
    ret = i2c_master_transmit(s_touch_dev_handle, chksum_write, 3, pdMS_TO_TICKS(100));
    if (ret != ESP_OK) {
        ESP_LOGE(TAG, "Failed to write GT911 checksum: %s", esp_err_to_name(ret));
        return false;
    }
    ESP_LOGI(TAG, "GT911 checksum written: 0x%02X", checksum);

    // Write config_fresh (at 0x8100) to apply new config
    uint8_t fresh_write[3] = {0x81, 0x00, 0x01};
    ret = i2c_master_transmit(s_touch_dev_handle, fresh_write, 3, pdMS_TO_TICKS(100));
    if (ret != ESP_OK) {
        ESP_LOGE(TAG, "Failed to write GT911 config_fresh: %s", esp_err_to_name(ret));
        return false;
    }
    ESP_LOGI(TAG, "GT911 config_fresh written");

    // Wait for config to apply
    vTaskDelay(pdMS_TO_TICKS(100));

    // Verify config by reading back
    ret = i2c_master_transmit(s_touch_dev_handle, read_addr, 2, pdMS_TO_TICKS(50));
    if (ret == ESP_OK) {
        ret = i2c_master_receive(s_touch_dev_handle, config, 6, pdMS_TO_TICKS(50));  // Read version + x_res + y_res + touch_num
        if (ret == ESP_OK) {
            uint16_t verify_x = config[1] | (config[2] << 8);
            uint16_t verify_y = config[3] | (config[4] << 8);
            ESP_LOGI(TAG, "GT911 config verify: version=%u, x_res=%u, y_res=%u, touch_num=%u",
                     config[0], verify_x, verify_y, config[5]);
        }
    }

    s_touch_initialized = true;
    ESP_LOGI(TAG, "GT911 touch initialized successfully");
    return true;
}

// One look at the GT911. It sets bit 7 of its status register when a scan is ready and keeps it until it is
// cleared; without that bit there is nothing new (not: no finger). False if there was nothing new.
static bool read_touch(bool &pressed, int16_t &x, int16_t &y) {
    const uint8_t status_addr[2] = {0x81, 0x4E};
    uint8_t status = 0;
    if (i2c_master_transmit_receive(s_touch_dev_handle, status_addr, 2, &status, 1, 50) != ESP_OK ||
        !(status & 0x80))
        return false;

    bool ok = true;
    pressed = (status & 0x0F) > 0;
    if (pressed) {
        // the first point: track id, x, y, size, the low byte first
        const uint8_t point_addr[2] = {0x81, 0x4F};
        uint8_t point[7] = {0};
        ok = i2c_master_transmit_receive(s_touch_dev_handle, point_addr, 2, point, sizeof(point), 50) == ESP_OK;
        const int raw_x = point[1] | (point[2] << 8);
        const int raw_y = point[3] | (point[4] << 8);
        x = static_cast<int16_t>(std::clamp(raw_y, 0, kWidth - 1));
        y = static_cast<int16_t>(std::clamp(kHeight - raw_x, 0, kHeight - 1));
    }
    const uint8_t clear[3] = {0x81, 0x4E, 0x00};
    i2c_master_transmit(s_touch_dev_handle, clear, sizeof(clear), 50);
    return ok;
}

static void finger_at(int x, int64_t us, bool down) {
    portENTER_CRITICAL(&s_show_lock);
    const int ms = static_cast<int>((us - s_finger.us) / 1000);
    if (down || ms > 100)
        s_finger.speed = 0;
    else if (ms > 0)
        s_finger.speed = (s_finger.speed + (x - s_finger.x) * 256 / ms) / 2;
    s_finger.x = x;
    s_finger.us = us;
    portEXIT_CRITICAL(&s_show_lock);
}

// The touch in a task of its own: drawing a page takes some hundred milliseconds, and a tap in that time must not
// get lost. Every press and release goes into the queue; a move only while there is room for those.
static void touch_task(void *) {
    constexpr int64_t kLostUs = 150 * 1000;   // a finger down is reported on every scan: silence, and it has gone
    constexpr UBaseType_t kKeepFree = 8;
    TouchSample last{};
    int64_t seen = 0;
    for (;;) {
        vTaskDelay(pdMS_TO_TICKS(5));
        const int64_t now = esp_timer_get_time();
        TouchSample sample = last;
        const bool read = read_touch(sample.pressed, sample.x, sample.y);
        if (read && sample.pressed)
            finger_at(kWidth - sample.y, now, !last.pressed);   // as DisplayS3.cpp turns it
        if (read)
            seen = now;
        else if (last.pressed && now - seen > kLostUs)
            sample.pressed = false;
        else
            continue;
        const bool edge = sample.pressed != last.pressed;
        const bool moved = sample.pressed && (sample.x != last.x || sample.y != last.y);
        if (!edge && (!moved || uxQueueSpacesAvailable(s_touch_queue) <= kKeepFree))
            continue;
        sample.ms = now / 1000;
        if (xQueueSend(s_touch_queue, &sample, 0) != pdPASS)
            continue;   // full: `last` stays, so the edge is sent with the next look
        last = sample;
        if (s_touch_notify)
            s_touch_notify();
    }
}

// Public API to initialize the display hardware
bool display_hardware_init() {
    ESP_LOGI(TAG, "Initializing S3 display hardware...");

    // Initialize ST7701S + RGB panel first (matching the working reference order),
    // then enable the backlight once the framebuffer is black and ready.
    if (!init_st7701_panel()) {
        return false;
    }

    s_framebuffer_mutex = xSemaphoreCreateMutex();
    if (!s_framebuffer_mutex) {
        ESP_LOGE(TAG, "Failed to create framebuffer mutex");
        return false;
    }

    if (!init_lvgl_display()) {
        return false;
    }

    if (!init_backlight()) {
        return false;
    }

    // Initialize touch
    if (!init_touch()) {
        // Touch is optional, continue without it
        ESP_LOGW(TAG, "Touch initialization failed, continuing without touch");
    }

    if (s_touch_initialized) {
        s_touch_queue = xQueueCreate(64, sizeof(TouchSample));   // 0.5 s: they wait while a page glides
        if (!s_touch_queue || xTaskCreate(touch_task, "s3_touch", 3072, nullptr, 6, nullptr) != pdPASS)
            ESP_LOGE(TAG, "Failed to start the touch task, continuing without touch");
    }

    ESP_LOGI(TAG, "S3 display hardware initialized successfully");
    return true;
}

lv_obj_t *display_screen() {
    return s_lvgl_display ? lv_display_get_screen_active(s_lvgl_display) : nullptr;
}

lv_obj_t *display_layer() {
    return s_lvgl_display ? lv_display_get_layer_top(s_lvgl_display) : nullptr;
}

void display_draw_now() { lv_refr_now(s_lvgl_display); }

void display_touch_drop() {
    TouchSample sample;
    while (s_touch_queue && uxQueueMessagesWaiting(s_touch_queue) > 1)
        xQueueReceive(s_touch_queue, &sample, 0);
}

bool display_framebuffer_lock() {
    if (!lvgl_port_lock(0)) {
        ESP_LOGE(TAG, "Failed to lock LVGL for renderer access");
        return false;
    }
    if (!s_framebuffer_mutex ||
        xSemaphoreTake(s_framebuffer_mutex, portMAX_DELAY) != pdTRUE) {
        ESP_LOGE(TAG, "Failed to lock the renderer framebuffer");
        lvgl_port_unlock();
        return false;
    }
    return true;
}

void display_framebuffer_unlock() {
    if (s_framebuffer_mutex)
        xSemaphoreGive(s_framebuffer_mutex);
    lvgl_port_unlock();
}

void display_page(int from, const std::string &page) {
    s_page_from = from;
    s_page_id = page_id(page);
    s_page_drawing = true;
}

// Frees what the LCD does not show any more.
static void free_gone() {
    std::erase_if(s_gone, [](Packed *p) {
        portENTER_CRITICAL(&s_show_lock);
        const Shown &w = s_show;
        const bool used = p == w.front.packed || p == w.head.packed || p == w.coming.packed || p == w.asked.packed || std::find(std::begin(s_composing), std::end(s_composing), p) != std::end(s_composing) ||
                          (w.way != Way::Still && (p == w.side[0].packed || p == w.side[1].packed));
        portEXIT_CRITICAL(&s_show_lock);
        if (!used)
            heap_caps_free(p);
        return !used;
    });
}

static View kept_of(const std::string &page) {
    for (Kept &k : s_kept) {
        if (k.page != page)
            continue;
        k.used = ++s_kept_used;
        return {nullptr, k.picture, page_id(page)};
    }
    return {nullptr, nullptr, page_id(page)};
}

// Packs a line of a picture, or only counts the words that takes.
static size_t pack_line(const uint16_t *row, const Line &line, uint16_t *to) {
    size_t words = 1 + line.count * 3;
    if (to)
        to[0] = line.count;
    for (int i = 0; i < line.count; i++) {
        if (line.part[i].glass) {
            const uint16_t stretch[3] = {line.part[i].from, line.part[i].to, static_cast<uint16_t>(kThrough | line.part[i].glass)};
            if (to)
                std::memcpy(to + 1 + i * 3, stretch, sizeof(stretch));
            continue;
        }
        const size_t begin = words;
        const uint16_t *p = row + line.part[i].from, *const end = row + line.part[i].to, *plain = p;
        const auto put_plain = [&](const uint16_t *until) {
            if (until == plain)
                return;
            if (to) {
                to[words] = static_cast<uint16_t>(until - plain);
                std::memcpy(to + words + 1, plain, (until - plain) * 2);
            }
            words += 1 + (until - plain);
        };
        while (p < end) {
            const uint16_t *q = p + 1;
            while (q < end && *q == *p)
                q++;
            if (q - p >= 6) {
                put_plain(p);
                if (to) {
                    to[words] = static_cast<uint16_t>(kRun | (q - p));
                    to[words + 1] = *p;
                }
                words += 2;
                plain = q;
            }
            p = q;
        }
        put_plain(end);
        if (to) {
            const uint16_t stretch[3] = {line.part[i].from, line.part[i].to, static_cast<uint16_t>(words - begin)};
            std::memcpy(to + 1 + i * 3, stretch, sizeof(stretch));
        }
    }
    return words;
}

// A place for a page packed into so many words; the one kept of it before goes.
static Packed *room_to_keep(const std::string &page, bool row, bool gently, size_t words) {
    const auto give_up = [](auto which) {
        s_gone.push_back(which->picture);
        s_kept.erase(which);
        free_gone();
    };
    const auto old = [&] { return std::find_if(s_kept.begin(), s_kept.end(), [&](const Kept &k) { return k.page == page; }); };
    free_gone();
    const size_t bytes = sizeof(Packed) + words * 2;
    Packed *made = nullptr;
    for (;;) {
        if (heap_caps_get_free_size(MALLOC_CAP_SPIRAM) > (row ? kKeepFreeRow : kKeepFree) + bytes)
            made = static_cast<Packed *>(heap_caps_malloc(bytes, MALLOC_CAP_SPIRAM));
        if (made)
            break;
        auto oldest = s_kept.end();
        for (auto k = s_kept.begin(); k != s_kept.end(); ++k)
            if (k->page != page && !(k->row && (!row || gently)) &&
                (oldest == s_kept.end() || (k->row != oldest->row ? oldest->row : k->used < oldest->used)))
                oldest = k;
        // one of the row goes only if that is enough: all of them went for the one with a photo while the next photo loaded
        if (oldest != s_kept.end() && oldest->row &&
            heap_caps_get_free_size(MALLOC_CAP_SPIRAM) + heap_caps_get_allocated_size(oldest->picture) <= kKeepFreeRow + bytes)
            oldest = s_kept.end();
        if (oldest == s_kept.end()) {   // the page's old one at last, if that is enough: rather an old one than none
            oldest = old();
            if (oldest == s_kept.end() || heap_caps_get_free_size(MALLOC_CAP_SPIRAM) + heap_caps_get_allocated_size(oldest->picture) <=
                                              (row ? kKeepFreeRow : kKeepFree) + bytes)
                return nullptr;
        }
        give_up(oldest);
    }
    if (const auto before = old(); before != s_kept.end())
        give_up(before);
    return made;
}

void display_keep(const std::string &page, bool row, bool gently) {
    if (page.empty() || s_page_drawing)   // the page before was never drawn: what is on show is another one yet
        return;
    const uint16_t *const picture = s_next.load();
    const Line *const lines = find_parts(picture);
    if (!lines)
        return;
    size_t words = 0;
    for (int y = 0; y < kHeight; y++)
        words += pack_line(picture + y * kWidth, lines[y], nullptr);
    Packed *const made = room_to_keep(page, row, gently, words);
    if (!made)
        return;
    uint16_t *to = made->data;
    for (int y = 0; y < kHeight; y++) {
        made->line[y] = static_cast<uint32_t>(to - made->data);
        to += pack_line(picture + y * kWidth, lines[y], to);
    }
    s_kept.push_back({page, made, ++s_kept_used, row});
}

/* A second display of LVGL's that nobody sees: pages are drawn there strip by strip, and each strip is packed at once. */
static lv_display_t *s_unseen = nullptr;
static struct Strips {
    std::unique_ptr<Finder> finder;   // while a page is taken
    std::vector<uint16_t> data;
    std::vector<uint32_t> line;
    bool whole = true;
    Panes panes;
} s_strips;

static void take_strip(lv_display_t *display, const lv_area_t *area, uint8_t *pixels) {
    static Line line;
    Strips &s = s_strips;
    const int width = area->x2 - area->x1 + 1;
    const uint32_t stride = lv_draw_buf_width_to_stride(width, LV_COLOR_FORMAT_RGB565);
    for (int y = area->y1; s.finder && y <= area->y2; y++, pixels += stride) {
        const int have = static_cast<int>(s.line.size());
        if (y < have)
            continue;   // LVGL draws one around what it is asked for
        if (width != kWidth || y > have) {
            s.whole = false;
            break;
        }
        const auto *const row = reinterpret_cast<const uint16_t *>(pixels);
        s.finder->find(row, y, line);
        const size_t at = s.data.size();
        s.line.push_back(static_cast<uint32_t>(at));
        s.data.resize(at + pack_line(row, line, nullptr));
        pack_line(row, line, s.data.data() + at);
    }
    lv_display_flush_ready(display);
}

lv_obj_t *display_unseen(bool layer) {
    constexpr int kLines = 16;
    if (!s_unseen) {
        void *const part = heap_caps_aligned_alloc(64, kLines * kWidth * sizeof(uint16_t), MALLOC_CAP_INTERNAL | MALLOC_CAP_8BIT);
        if (!part || !(s_unseen = lv_display_create(kWidth, kHeight))) {
            heap_caps_free(part);
            return nullptr;
        }
        lv_display_set_color_format(s_unseen, LV_COLOR_FORMAT_RGB565);
        lv_display_set_buffers(s_unseen, part, nullptr, kLines * kWidth * sizeof(uint16_t), LV_DISPLAY_RENDER_MODE_PARTIAL);
        lv_display_set_flush_cb(s_unseen, take_strip);
        lv_display_set_theme(s_unseen, nullptr);
        lv_display_enable_invalidation(s_unseen, false);   // drawn when display_keep_unseen asks for it alone
        lv_obj_t *const screen = lv_display_get_screen_active(s_unseen);
        lv_obj_remove_flag(screen, LV_OBJ_FLAG_SCROLLABLE);
        lv_obj_set_scrollbar_mode(screen, LV_SCROLLBAR_MODE_OFF);
        lv_obj_set_style_pad_all(screen, 0, 0);
        lv_obj_set_style_border_width(screen, 0, 0);
        lv_obj_set_style_bg_color(screen, lv_color_black(), 0);
        lv_obj_set_style_bg_opa(screen, LV_OPA_COVER, 0);
    }
    return layer ? lv_display_get_layer_top(s_unseen) : lv_display_get_screen_active(s_unseen);
}

Taken display_keep_unseen(const std::string &page, bool row, bool first, bool gently) {
    constexpr int kLines = 32;   // a step's: a finger that comes down meanwhile waits for it
    Strips &s = s_strips;
    if (!s_unseen || !s_background_known || page.empty())
        return Taken::Failed;
    if (first) {
        s.panes.count = 0;
        for (lv_obj_t *const root : {lv_display_get_screen_active(s_unseen), lv_display_get_layer_top(s_unseen)}) {
            lv_obj_update_layout(root);
            find_panes(s.panes, root);
        }
        s.finder = std::make_unique<Finder>(s.panes);
        s.whole = true;
        s.data.clear();
        s.line.clear();
    }
    if (!s.finder)   // given up: other glasses, another background
        return Taken::Failed;
    const lv_area_t lines{0, static_cast<int32_t>(s.line.size()), kWidth - 1, static_cast<int32_t>(s.line.size()) + kLines - 1};
    lv_display_enable_invalidation(s_unseen, true);
    lv_obj_invalidate_area(lv_display_get_screen_active(s_unseen), &lines);
    lv_refr_now(s_unseen);
    lv_display_enable_invalidation(s_unseen, false);
    if (s.whole && s.line.size() > static_cast<size_t>(lines.y2) && s.line.size() < kHeight)
        return Taken::Part;
    s.finder.reset();
    Packed *const made = s.whole && s.line.size() == kHeight ? room_to_keep(page, row, gently, s.data.size()) : nullptr;
    if (made) {
        std::copy(s.line.begin(), s.line.end(), made->line);
        std::copy(s.data.begin(), s.data.end(), made->data);
        s_kept.push_back({page, made, ++s_kept_used, row});
    }
    std::vector<uint16_t>().swap(s.data);   // "= {}" would keep its memory, up to 190 KB
    return made ? Taken::Whole : Taken::Failed;
}

void display_forget() {
    for (Kept &k : s_kept)
        s_gone.push_back(k.picture);
    s_kept.clear();
    free_gone();
}

void display_make_room() {
    constexpr size_t kPicture = 1600 * 1024;   // a progressive JPEG's working memory, the picture and some to spare
    while (!s_kept.empty() && heap_caps_get_free_size(MALLOC_CAP_SPIRAM) < kPicture) {
        const auto oldest = std::min_element(s_kept.begin(), s_kept.end(), [](const Kept &a, const Kept &b) { return a.row != b.row ? b.row : a.used < b.used; });
        if (oldest->row) {   // only they are left: a swipe would bring an empty page, and little is won
            size_t all = 0;
            for (const Kept &k : s_kept)
                all += heap_caps_get_allocated_size(k.picture);
            if (all <= kKeepFreeRow)
                return;
        }
        s_gone.push_back(oldest->picture);
        s_kept.erase(oldest);
        free_gone();
    }
}

bool display_has(const std::string &page) {
    return std::any_of(s_kept.begin(), s_kept.end(), [&](const Kept &k) { return k.page == page && !k.stale; });
}

bool display_kept(const std::string &page) {
    return std::any_of(s_kept.begin(), s_kept.end(), [&](const Kept &k) { return k.page == page; });
}

bool display_stale(const std::string &page) {
    bool any = false;
    for (Kept &k : s_kept)
        if (page.empty() || k.page == page) {
            any |= !k.stale;
            k.stale = true;
        }
    return any;
}

static std::shared_ptr<const uint16_t> s_background_held, s_background_before;   // the renderer's own, not a copy

// The glasses from the start, for other colours; not while a kept picture is on show or about to be: it is drawn with them.
static void renew_glasses() {
    portENTER_CRITICAL(&s_show_lock);
    const Shown &w = s_show;
    const bool used = w.way != Way::Still || w.front.packed || w.ask != Shown::Ask::Nothing;
    portEXIT_CRITICAL(&s_show_lock);
    s_glass_full = used;   // then the next time
    if (used)
        return;
    s_glass_count = 0;
    for (Parts &p : s_parts)
        p.known = false;
    display_forget();
    s_strips.finder.reset();
}

void display_background(std::shared_ptr<const uint16_t> picture, bool renew) {
    constexpr int64_t kRenewUs = 300'000'000;   // more colours than glasses on the pages: not over and over
    static int64_t renewed = -kRenewUs;
    if (const int64_t now = esp_timer_get_time(); renew && s_glass_full && now - renewed >= kRenewUs) {
        renew_glasses();
        if (!s_glass_full)
            renewed = now;
    }
    static int64_t changed = 0;
    if (s_background_before && esp_timer_get_time() - changed > 200'000)   // no picture is put together with it any more
        s_background_before.reset();
    if (!picture || picture == s_background_held)
        return;
    if (s_background_before)   // two changes at once: the next time
        return;
    const bool same = s_background_held && std::memcmp(s_background_held.get(), picture.get(), kFramebufferBytes) == 0;
    s_background_before = std::exchange(s_background_held, std::move(picture));
    changed = esp_timer_get_time();
    s_background = s_background_held.get();
    if (same)
        return;   // unpacked anew
    for (Seen *seen : s_seen)
        if (seen)
            std::fill(std::begin(seen->ready), std::end(seen->ready), false);
    s_background_known = true;
    for (Parts &p : s_parts)
        p.known = false;
    display_forget();   // they lie on the one before
    s_strips.finder.reset();
    renew_glasses();    // with the background the tiles' colours are others as a rule
}

void display_touched() {
    if (s_show.way == Way::Still)
        find_parts(s_next.load());
}

void display_stand(int lines) { s_moving_lines.store(kHeight - lines, std::memory_order_relaxed); }

bool display_drawn() { return !s_page_drawing; }

void display_log_late() {
    static int logged = 0;
    static int64_t next = 0;   // once a minute at most: while the flash is written it is late picture after picture
    const int count = s_late_count.load(std::memory_order_relaxed);
    const int64_t now = esp_timer_get_time();
    if (count == logged || now < next)
        return;
    const int line = s_late_line.load(std::memory_order_relaxed);
    ESP_LOGW(TAG, "The LCD's lines came late %d times, up to %d us at line %d (%d times since the start)", count - logged,
             s_late_us.exchange(0, std::memory_order_relaxed), line, count);
    logged = count;
    next = now + 60 * 1000000;
}

bool display_moving() {
    portENTER_CRITICAL(&s_show_lock);
    const bool moving = s_show.way != Way::Still || (s_show.ask == Shown::Ask::Jump && s_show.asked_from != 0);
    portEXIT_CRITICAL(&s_show_lock);
    return moving;
}

bool display_resting() {
    portENTER_CRITICAL(&s_show_lock);
    const bool rests = s_show.way == Way::Still && s_show.ask == Shown::Ask::Nothing;
    portEXIT_CRITICAL(&s_show_lock);
    return rests && !s_page_drawing;
}

// From the next picture on. False while a page moves.
static bool ask(Shown::Ask what, const View &picture, int from = 0) {
    portENTER_CRITICAL(&s_show_lock);
    const bool now = s_show.way == Way::Still;
    if (now) {
        s_show.asked = picture;
        s_show.asked_from = from;
        s_show.ask = what;
    }
    portEXIT_CRITICAL(&s_show_lock);
    return now;
}

void display_busy(const std::string &page, int x, int y) {
    const uint32_t id = page.empty() ? 0 : page_id(page);
    portENTER_CRITICAL(&s_show_lock);
    if (s_busy.page != id)
        s_busy = {s_show.front.page == id ? 0 : id, x, y, esp_timer_get_time()};
    portEXIT_CRITICAL(&s_show_lock);
}

bool display_jump(const std::string &page, int from) {
    const View kept = kept_of(page);
    if (!kept.packed || !display_has(page) || s_show.front.page == kept.page)
        return false;
    if (from != 0)
        display_touched();
    return ask(Shown::Ask::Jump, kept, from);
}

bool display_follow(int down_x, const std::string &right, const std::string &left) {
    if (right.empty() && left.empty())
        return false;
    display_touched();   // if it was drawn anew since
    const View side[2] = {kept_of(right), kept_of(left)};
    portENTER_CRITICAL(&s_show_lock);
    const bool still = s_show.way == Way::Still && s_show.ask == Shown::Ask::Nothing;
    if (still) {
        s_show.side[0] = side[0];
        s_show.side[1] = side[1];
        s_show.has[0] = !right.empty();
        s_show.has[1] = !left.empty();
        s_show.down_x = down_x;
        s_show.speed = 0;
        s_show.blank = s_show.front.full ? s_show.front.full[0] : 0;
        s_show.way = Way::Follow;
    }
    portEXIT_CRITICAL(&s_show_lock);
    return still;
}

void display_beside(const std::string &page) {
    const View view = kept_of(page);
    portENTER_CRITICAL(&s_show_lock);
    const auto fill = [&](View &v) {
        if (v.page == view.page && !v.packed && !v.full)
            v = view;
    };
    if (s_show.way == Way::Follow) {
        fill(s_show.side[0]);
        fill(s_show.side[1]);
    } else if (s_show.way == Way::Glide) {
        fill(s_show.coming);
    }
    portEXIT_CRITICAL(&s_show_lock);
}

void display_let_go(int from) {
    portENTER_CRITICAL(&s_show_lock);
    if (s_show.way == Way::Follow) {
        s_show.to = from * kWidth;
        s_show.way = Way::Glide;
        if (from != 0)   // the finger may have come back over the middle since: the page asked for
            s_show.coming = s_show.side[from > 0 ? 0 : 1];
    }
    portEXIT_CRITICAL(&s_show_lock);
}

void display_present() {
    if (!s_lvgl_display)
        return;
    const esp_err_t err = lvgl_port_task_wake(LVGL_PORT_EVENT_DISPLAY, nullptr);
    if (err != ESP_OK) {
        ESP_LOGE(TAG, "Failed to wake LVGL display task: %s", esp_err_to_name(err));
    }
}

bool display_get_touch(int16_t *x, int16_t *y, bool *pressed, int64_t *ms) {
    TouchSample sample;
    if (!s_touch_queue || xQueueReceive(s_touch_queue, &sample, 0) != pdPASS)
        return false;
    *x = sample.x;
    *y = sample.y;
    *pressed = sample.pressed;
    *ms = sample.ms;
    return true;
}

void display_on_touch(void (*notify)()) { s_touch_notify = notify; }

static std::atomic<uint8_t> s_brightness{100};   // as init_backlight leaves it

ScreenInfo display_screen_info() {
    return {kWidth, kHeight, static_cast<int>(kTiming.pclk_hz), static_cast<double>(kTiming.pclk_hz) / (kLineClocks * kPictureLines),
            s_touch_answered, s_touch_firmware, s_brightness};
}

static std::atomic<bool> s_dark{false};

void display_dark(bool dark) {
    s_dark = dark;
    ledc_set_duty(LEDC_LOW_SPEED_MODE, LEDC_CHANNEL_0, dark ? 0 : s_brightness * kFullLight / 100);
    ledc_update_duty(LEDC_LOW_SPEED_MODE, LEDC_CHANNEL_0);
}

// Set backlight brightness (0-100)
void display_set_backlight(uint8_t brightness) {
    if (brightness > 100) brightness = 100;
    s_brightness = brightness;
    if (s_dark)
        return;   // display_dark(false) takes it
    uint32_t duty = brightness * kFullLight / 100;
    ESP_LOGI(TAG, "backlight brightness=%u duty=%u", brightness, static_cast<unsigned>(duty));
    ledc_set_duty(LEDC_LOW_SPEED_MODE, LEDC_CHANNEL_0, duty);
    ledc_update_duty(LEDC_LOW_SPEED_MODE, LEDC_CHANNEL_0);
}

// Get the I2C master bus handle (initialized by display_hardware_init)
i2c_master_bus_handle_t display_get_i2c_bus() {
    return s_i2c_bus_handle;
}

}  // namespace appdisplay::s3

/* In place of ESP-IDF's (--wrap, platformio.ini), for all that is written to the flash. */
// A core dump written after a crash: nothing runs any more, nothing to wait for.
struct panic_info_t;
extern "C" void __real_esp_core_dump_write(panic_info_t *info);
static bool s_crashed = false;
extern "C" void __wrap_esp_core_dump_write(panic_info_t *info) {
    s_crashed = true;
    __real_esp_core_dump_write(info);
}

extern "C" esp_err_t __real_esp_flash_erase_region(esp_flash_t *chip, uint32_t start, uint32_t len);
extern "C" esp_err_t __real_esp_flash_write(esp_flash_t *chip, const void *buffer, uint32_t address, uint32_t length);

extern "C" esp_err_t __wrap_esp_flash_erase_region(esp_flash_t *chip, uint32_t start, uint32_t len) {
    constexpr uint32_t kSector = 4096, kBlock = 65536;   // a block at once takes 0.2 s, its sectors one by one 0.4 s
    if (s_crashed || len % kSector != 0 || start % kSector != 0)
        return __real_esp_flash_erase_region(chip, start, len);
    esp_err_t err = ESP_OK;
    const uint32_t all = len;
    do {
        const uint32_t step = start % kBlock == 0 && len >= kBlock ? kBlock : std::min(len, kSector);
        const bool stopped = appdisplay::s3::lcd_stop();
        err = __real_esp_flash_erase_region(chip, start, step);
        if (appdisplay::s3::s_still) {
            if (all > kBlock)   // the firmware's place, not a setting saved
                appdisplay::s3::s_erased = static_cast<int>(static_cast<uint64_t>(all - len + step) * 100 / all);
            vTaskDelay(pdMS_TO_TICKS(10));   // nothing waits for the LCD: the others' turn, the idle task's too (its watchdog)
        }
        if (stopped)
            appdisplay::s3::lcd_go_on();
        start += step;
        len -= step;
    } while (err == ESP_OK && len > 0);
    return err;
}

// In small parts: the LCD gets its lines in between.
extern "C" esp_err_t __wrap_esp_flash_write(esp_flash_t *chip, const void *buffer, uint32_t address, uint32_t length) {
    if (s_crashed)
        return __real_esp_flash_write(chip, buffer, address, length);
    constexpr uint32_t kPart = 128;
    const auto *from = static_cast<const uint8_t *>(buffer);
    esp_err_t err = ESP_OK;
    do {
        const uint32_t part = std::min(length, kPart - address % kPart);
        err = __real_esp_flash_write(chip, from, address, part);
        from += part;
        address += part;
        length -= part;
    } while (err == ESP_OK && length > 0);
    return err;
}
