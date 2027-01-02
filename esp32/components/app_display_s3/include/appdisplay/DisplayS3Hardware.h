/*
   S3 display hardware driver declarations.
*/

#pragma once

#include <driver/i2c_master.h>

#include <memory>
#include <string>

typedef struct lv_obj_t lv_obj_t;

namespace appdisplay::s3 {

// Initialize display hardware (RGB panel, ST7701S, LVGL, backlight, touch)
bool display_hardware_init();

lv_obj_t *display_screen();
lv_obj_t *display_layer();   // over every page

// Serialize renderer writes with LVGL display refreshes.
bool display_framebuffer_lock();
void display_framebuffer_unlock();
void display_present();

// All with the lock held.
// The next picture is another page (Engine::picture_key). It slides in: 1 from the right, -1 from the left, 0 not. Where
// its kept picture is on show already it takes that one's place.
void display_page(int from, const std::string &page);
// `page` is on its way: its kept picture meanwhile, at once or sliding in. False when there is none.
bool display_jump(const std::string &page, int from);
/* `page` was asked for and there is no picture of it: a ring turns at x, y if it takes longer, until it is on show; "": no more */
void display_busy(const std::string &page, int x = 0, int y = 0);
// Keeps the picture on show as the last one of `page` (Engine::picture_key), to pull in beside another
// or to show at once when it is opened again.
// `row`: one of the swipe row, kept rather than others when room is short. `gently`: only if none of them has
// to go for it.
void display_keep(const std::string &page, bool row, bool gently = false);
bool display_has(const std::string &page);
/* What a page shows has changed since ("": any page's): its picture still slides in with a finger, but no longer stands
   for the page as it is asked for, and display_has() says no. True when it was up to date before. */
bool display_stale(const std::string &page);
bool display_kept(const std::string &page);   // there is one of it, be it an old one
void display_beside(const std::string &page);   // it has been kept just now: in beside the page being pulled, which waited for it
void display_make_room();   // kept pages given up until there is room to load a picture
void display_forget();   // all of them: another configuration
// The picture behind every page: it rests while they move.
void display_background(std::shared_ptr<const uint16_t> picture, bool renew = true);
bool display_resting();   // no page moves, and the one on show is drawn
void display_touched();   // a finger is down: gets ready to move the page
void display_log_late();  // says so in the log if the LCD had to wait for its picture
// So many of the lowest lines stand still while pages move: every page has the same there.
void display_stand(int lines);
/* The dots of `page`, drawn over the picture: they stand while the pages move, the lit one goes along, and
   they fade towards a page without them (count 0). cx, cy: the middle of all. */
struct Dots {
    int count = 0, lit = 0;
    int cx = 0, cy = 0;
    uint16_t colour = 0;
    int top = 0;   // so many of the upper lines (title, cross) stand still between the sheets of the page; halfway they become the next one's
    bool operator==(const Dots &) const = default;
};
bool display_dots(const std::string &page, const Dots &dots);   // true: other ones than the last time
void display_dots_ahead(const std::string &page, const Dots &dots);   // what they will be, until the page is drawn
void display_dots_forget();   // another configuration
bool display_drawn();     // the page of display_page is
bool display_moving();    // a page follows the finger or glides: LVGL drawing now would leave it too little time
/* A display of LVGL's nobody sees, to draw other pages on than the one on show: its screen, or what lies over that
   (`layer`); nullptr without the memory. What is on it is kept as the picture of `page`, in steps of about 20 ms: again
   until it is no Part any more. */
lv_obj_t *display_unseen(bool layer);
enum class Taken : uint8_t { Part, Whole, Failed };
Taken display_keep_unseen(const std::string &page, bool row, bool first, bool gently);
// The page moves with the finger that came down at down_x, `right` and `left` beside it ("": none there). False while
// another is still sliding.
bool display_follow(int down_x, const std::string &right, const std::string &left);
// The finger is gone: the page from the right (1) or left (-1) glides on into its place, 0: back.
void display_let_go(int from);

// The next touch: a press, a move or a release, in the order they came. False when there is none.
// On a release x and y are those of the last touch. `ms`: when it was.
bool display_get_touch(int16_t *x, int16_t *y, bool *pressed, int64_t *ms);

// `notify` is called (from the touch's task) when display_get_touch has something new.
void display_on_touch(void (*notify)());

// Set backlight brightness (0-100)
void display_set_backlight(uint8_t brightness);
// Off whatever the brightness is, and back: while the flash is written for long the LCD gets no lines.
void display_dark(bool dark);

/* What LVGL drew last (display_draw_now) on show without the CPU, the PSRAM or the flash, until display_still_end: for a
   firmware's upload. Only a simple picture on one colour has room. The lines from `bar_y` on that are the same are a bar
   to be filled: pixels of it, from its left. LVGL is not to draw meanwhile (display_framebuffer_lock). */
void display_draw_now();
bool display_still(int bar_y);
void display_still_bar(int from, int to, uint16_t colour);
void display_still_end();
// How much of the firmware's place is erased since, in percent.
int display_still_erased();
// The touches nobody looked at, but for the last one.
void display_touch_drop();

/* The screen for the web interface's status. */
struct ScreenInfo {
    int width, height;
    int pixel_clock_hz;
    double refresh_hz;
    bool touch;                // the touch chip answered as the panel started
    unsigned touch_firmware;   // its version, shown in hexadecimal; 0: not told
    int brightness;            // of the backlight now, 0: off
};
ScreenInfo display_screen_info();

// Get the I2C master bus handle (initialized by display_hardware_init)
// Allows sharing the bus with other I2C devices (e.g., BME280)
i2c_master_bus_handle_t display_get_i2c_bus();

}  // namespace appdisplay::s3