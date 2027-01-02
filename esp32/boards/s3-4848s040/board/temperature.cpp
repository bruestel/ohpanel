/*
   BME280 temperature and humidity sensor for ESP32-S3-4848S040.

   Shares the I2C bus with the GT911 touchscreen controller.
   The BME280 is optional hardware; if not present, readings are NAN.
*/

#include "temperature.h"

#include "appcfg/Config.h"
#include "appoh/OpenHab.h"
#include "appdisplay/DisplayS3Hardware.h"
#include "bme280/BME280.h"

#include <driver/temperature_sensor.h>
#include <esp_log.h>
#include <esp_timer.h>
#include <freertos/FreeRTOS.h>
#include <freertos/task.h>

#include <cmath>
#include <string>

namespace temperature {
namespace {

const char *const TAG = "temp_bme280";

constexpr int64_t kSampleUs = 30 * 1000000LL;    // 30 seconds
constexpr int64_t kReportUs = 60 * 1000000LL;    // 1 minute
constexpr int64_t kReportAnywayUs = 10 * 60 * 1000000LL;  // 10 minutes

constexpr int64_t kRetryUs = 5 * 60 * 1000000LL;  // a sensor that is not there is looked for again

bool g_wanted = false;   // as it was set at the start
int64_t g_next_try = 0;
int64_t g_next_sample = 0;
int64_t g_next_report = 0;
int64_t g_last_report = 0;
std::string g_reported;
double g_temperature = NAN;

void report_temperature(int64_t now) {
    const appcfg::Sensor s = appcfg::sensor();
    const double c = celsius();
    if (s.item.empty() || std::isnan(c) || !appoh::status().connected)
        return;
    char buf[16];
    snprintf(buf, sizeof(buf), "%.1f", c);
    if (buf == g_reported && now - g_last_report < kReportAnywayUs)
        return;
    if (appoh::send_state(s.item, buf)) {
        g_reported = buf;
        g_last_report = now;
    }
}

bool find() {
    // Get the shared I2C bus from the display hardware
    i2c_master_bus_handle_t bus = appdisplay::s3::display_get_i2c_bus();
    if (!bus) {
        ESP_LOGW(TAG, "I2C bus not available -- no BME280 temperature");
        return false;
    }

    // Try to initialize BME280 at standard address 0x76
    if (bme280::begin(bus, 0x76)) {
        ESP_LOGI(TAG, "BME280 initialized at 0x76");
        return true;
    }

    // Try alternate address 0x77
    if (bme280::begin(bus, 0x77)) {
        ESP_LOGI(TAG, "BME280 initialized at 0x77");
        return true;
    }

    return false;
}

}  // namespace

bool begin() {
    g_wanted = appcfg::sensor().bme280;
    if (!g_wanted)
        return false;
    g_next_try = esp_timer_get_time() + kRetryUs;
    if (find())
        return true;
    ESP_LOGW(TAG, "BME280 not detected -- no temperature sensor");
    return false;
}

void tick(int64_t now) {
    if (now < g_next_sample)
        return;
    g_next_sample = now + kSampleUs;

    if (g_wanted && !bme280::available() && now >= g_next_try) {
        g_next_try = now + kRetryUs;
        find();
    }
    if (bme280::available()) {
        const bme280::Reading reading = bme280::read();
        if (reading.valid) {
            g_temperature = reading.temperature_celsius;
        } else {
            if (!std::isnan(g_temperature)) {
                ESP_LOGW(TAG, "BME280 read failed -- sensor unavailable");
            }
            g_temperature = NAN;
        }
    } else {
        g_temperature = NAN;
    }

    if (now >= g_next_report) {
        g_next_report = now + kReportUs;
        report_temperature(now);
    }
}

double celsius() {
    if (std::isnan(g_temperature)) return NAN;
    return g_temperature + appcfg::sensor().offset_tenths / 10.0;
}

double raw_celsius() {
    return g_temperature;  // BME280 doesn't have a "raw" vs "corrected" distinction like NTC
}

bool available() {
    return bme280::available() && !std::isnan(g_temperature);
}

static double read_chip() {
    static const temperature_sensor_handle_t sensor = [] {
        const temperature_sensor_config_t config = TEMPERATURE_SENSOR_CONFIG_DEFAULT(20, 100);
        temperature_sensor_handle_t h = nullptr;
        if (temperature_sensor_install(&config, &h) != ESP_OK || temperature_sensor_enable(h) != ESP_OK) {
            ESP_LOGW(TAG, "The chip's temperature sensor does not start");
            h = nullptr;
        }
        return h;
    }();
    float c = NAN;
    return sensor && temperature_sensor_get_celsius(sensor, &c) == ESP_OK ? c : NAN;
}

// On core 0: it is read with the interrupts off for more than a millisecond, and the display's one on core 1
// (DisplayS3Hardware.cpp) must not wait that long.
double chip_celsius() {
    struct Reading {
        TaskHandle_t asks;
        double celsius;
    } reading{xTaskGetCurrentTaskHandle(), NAN};
    if (xTaskCreatePinnedToCore([](void *arg) {
            auto *const r = static_cast<Reading *>(arg);
            r->celsius = read_chip();
            xTaskNotifyGive(r->asks);
            vTaskDelete(nullptr);
        }, "chip_temp", 3072, &reading, 5, nullptr, 0) == pdPASS)
        ulTaskNotifyTake(pdTRUE, portMAX_DELAY);
    return reading.celsius;
}

}  // namespace temperature
