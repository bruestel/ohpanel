/*
   BME280 humidity sensor for ESP32-S3-4848S040.

   Shares the I2C bus with the GT911 touchscreen controller.
   The BME280 is optional hardware; if not present, readings are NAN.
*/

#include "humidity.h"

#include "appcfg/Config.h"
#include "appoh/OpenHab.h"
#include "bme280/BME280.h"

#include <esp_log.h>

#include <cmath>
#include <string>

namespace humidity {
namespace {

const char *const TAG = "humidity_bme280";

constexpr int64_t kSampleUs = 30 * 1000000LL;    // 30 seconds
constexpr int64_t kReportUs = 60 * 1000000LL;    // 1 minute
constexpr int64_t kReportAnywayUs = 10 * 60 * 1000000LL;  // 10 minutes

int64_t g_next_sample = 0;
int64_t g_next_report = 0;
int64_t g_last_report = 0;
std::string g_reported;
double g_humidity = NAN;

void report_humidity(int64_t now) {
    const appcfg::Sensor s = appcfg::sensor();
    const double h = percent();
    if (s.humidity_item.empty() || std::isnan(h) || !appoh::status().connected)
        return;
    char buf[16];
    snprintf(buf, sizeof(buf), "%.1f", h);
    if (buf == g_reported && now - g_last_report < kReportAnywayUs)
        return;
    if (appoh::send_state(s.humidity_item, buf)) {
        g_reported = buf;
        g_last_report = now;
    }
}

}  // namespace

bool begin() {
    // The BME280 is initialized by temperature::begin()
    // We just check if it's available
    if (bme280::available()) {
        ESP_LOGI(TAG, "BME280 humidity sensor available");
        return true;
    }
    ESP_LOGW(TAG, "BME280 not available -- no humidity sensor");
    return false;
}

void tick(int64_t now) {
    if (now < g_next_sample)
        return;
    g_next_sample = now + kSampleUs;

    if (bme280::available()) {
        // Use the cached reading from temperature::tick (which runs first and does the actual I2C read)
        const bme280::Reading reading = bme280::last_reading();
        if (reading.valid && reading.timestamp_us > 0) {
            g_humidity = reading.humidity_percent;
        } else {
            if (!std::isnan(g_humidity)) {
                ESP_LOGW(TAG, "BME280 reading not available");
            }
            g_humidity = NAN;
        }
    } else {
        g_humidity = NAN;
    }

    if (now >= g_next_report) {
        g_next_report = now + kReportUs;
        report_humidity(now);
    }
}

double percent() {
    if (std::isnan(g_humidity)) return NAN;
    return g_humidity + appcfg::sensor().humidity_offset_tenths / 10.0;
}

bool available() {
    return bme280::available() && !std::isnan(g_humidity);
}

}  // namespace humidity