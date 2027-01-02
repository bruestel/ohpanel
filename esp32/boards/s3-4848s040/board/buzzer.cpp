/*
   The tones on the speaker (buzzer.h).
*/

#include "buzzer.h"

#include "appcfg/Config.h"
#include "board.h"

#include <driver/i2s_std.h>
#include <esp_log.h>
#include <freertos/FreeRTOS.h>
#include <freertos/semphr.h>
#include <freertos/task.h>

#include <algorithm>
#include <cmath>
#include <numbers>
#include <span>

namespace buzzer {
namespace {

const char *const TAG = "speaker";

constexpr int kRate = 44100;
constexpr int kFrames = 256;                  // written at once, 6 ms: as soon a new tone cuts in
constexpr int kBuffers = 4;
constexpr float kPeak = 20000;                // of 32767 at volume 100: a small speaker rattles at more
constexpr float kStep = 1.0f / (kRate / 250); // the loudness from nothing to full in 4 ms: a jump would click

i2s_chan_handle_t g_out = nullptr;
TaskHandle_t g_task = nullptr;
SemaphoreHandle_t g_mx = nullptr;
std::vector<Note> g_next;   // what play() handed over, under g_mx
int g_next_volume = 0;

/* The ear hears the sound pressure on a logarithmic scale: the amplitude grows with the square of the volume. */
float gain_of(int volume) {
  const float v = std::clamp(volume, 0, 100) / 100.0f;
  return v * v;
}

/* The wave from one note into the next, without a jump. */
struct Wave {
  float phase = 0, gain = 0;

  void write(int hz, float target, int frames) {
    static int16_t out[kFrames][2];   // left and right the same: which the amplifier takes is wired on the board
    const float turn = 2 * std::numbers::pi_v<float> * hz / kRate;
    while (frames > 0) {
      const int n = std::min(frames, kFrames);
      for (auto &frame : std::span(out, n)) {
        gain += std::clamp(target - gain, -kStep, kStep);
        phase += turn;
        if (phase > 2 * std::numbers::pi_v<float>)
          phase -= 2 * std::numbers::pi_v<float>;
        frame[0] = frame[1] = static_cast<int16_t>(kPeak * gain * std::sin(phase));
      }
      size_t written;
      i2s_channel_write(g_out, out, n * sizeof(out[0]), &written, portMAX_DELAY);
      frames -= n;
    }
  }
};

void task(void *) {
  for (;;) {
    ulTaskNotifyTake(pdTRUE, portMAX_DELAY);
    std::vector<Note> notes;
    int volume;
    xSemaphoreTake(g_mx, portMAX_DELAY);
    notes.swap(g_next);
    volume = g_next_volume;
    xSemaphoreGive(g_mx);
    if (notes.empty())
      continue;
    if (i2s_channel_enable(g_out) != ESP_OK)   // the amplifier's clock: only while something plays
      continue;
    Wave wave;
    int hz = 0;
    bool cut = false;
    for (const Note &n : notes) {
      const float target = n.hz ? gain_of((volume * n.level + 99) / 100) : 0;
      if (n.hz)
        hz = n.hz;   // a pause: the note before it fades out
      for (int left = std::max<int>(1, n.ms) * kRate / 1000; left > 0 && !cut; left -= kFrames) {
        wave.write(hz, target, std::min(left, kFrames));
        cut = ulTaskNotifyTake(pdFALSE, 0) > 0;
      }
      if (cut)
        break;
    }
    // to silence, and that through all buffers before the clock stops
    wave.write(hz, 0, kRate / 250 + kFrames * (kBuffers + 1));
    i2s_channel_disable(g_out);
    if (cut)
      xTaskNotifyGive(g_task);   // given back: the next round of the loop takes the new tone
  }
}

}  // namespace

bool begin() {
  if (!appcfg::connector().speaker)
    return false;
  i2s_chan_config_t channel = I2S_CHANNEL_DEFAULT_CONFIG(I2S_NUM_AUTO, I2S_ROLE_MASTER);
  channel.dma_desc_num = kBuffers;
  channel.dma_frame_num = kFrames;
  channel.auto_clear_after_cb = true;
  i2s_std_config_t config = {
      .clk_cfg = I2S_STD_CLK_DEFAULT_CONFIG(kRate),
      .slot_cfg = I2S_STD_PHILIPS_SLOT_DEFAULT_CONFIG(I2S_DATA_BIT_WIDTH_16BIT, I2S_SLOT_MODE_STEREO),
      .gpio_cfg = {.mclk = I2S_GPIO_UNUSED,
                   .bclk = board::PIN_SPEAKER_BCLK,
                   .ws = board::PIN_SPEAKER_WS,
                   .dout = board::PIN_SPEAKER_DATA,
                   .din = I2S_GPIO_UNUSED,
                   .invert_flags = {}},
  };
  if (i2s_new_channel(&channel, &g_out, nullptr) != ESP_OK || i2s_channel_init_std_mode(g_out, &config) != ESP_OK) {
    ESP_LOGE(TAG, "No I2S for the speaker");
    return false;
  }
  g_mx = xSemaphoreCreateMutex();
  if (!g_mx || xTaskCreate(task, "speaker", 3072, nullptr, 5, &g_task) != pdPASS) {
    ESP_LOGE(TAG, "No memory for the speaker's task");
    g_task = nullptr;
    return false;
  }
  return true;
}

void stop() {
  if (!g_task)
    return;
  xSemaphoreTake(g_mx, portMAX_DELAY);
  g_next.clear();   // nothing next: what plays is cut off, then silence
  xSemaphoreGive(g_mx);
  xTaskNotifyGive(g_task);
}

void play(const std::vector<Note> &notes, int volume) {
  if (!g_task || notes.empty() || volume <= 0)
    return;
  xSemaphoreTake(g_mx, portMAX_DELAY);
  g_next = notes;
  g_next_volume = volume;
  xSemaphoreGive(g_mx);
  xTaskNotifyGive(g_task);
}

}  // namespace buzzer
