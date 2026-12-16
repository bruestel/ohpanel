/*
   BME280 temperature, humidity, and pressure sensor driver.
*/

#include "bme280/BME280.h"

#include <driver/i2c_master.h>
#include <esp_log.h>
#include <esp_timer.h>
#include <freertos/FreeRTOS.h>
#include <freertos/task.h>

#include <cmath>
#include <cstring>

namespace bme280 {

static const char *const TAG = "bme280";

// BME280 registers
static constexpr uint8_t REG_ID = 0xD0;
static constexpr uint8_t REG_RESET = 0xE0;
static constexpr uint8_t REG_CTRL_HUM = 0xF2;
static constexpr uint8_t REG_STATUS = 0xF3;
static constexpr uint8_t REG_CTRL_MEAS = 0xF4;
static constexpr uint8_t REG_CONFIG = 0xF5;
static constexpr uint8_t REG_PRESS_MSB = 0xF7;
static constexpr uint8_t REG_TEMP_MSB = 0xFA;
static constexpr uint8_t REG_HUM_MSB = 0xFD;
static constexpr uint8_t REG_CALIB_00 = 0x88;
static constexpr uint8_t REG_CALIB_26 = 0xE1;
static constexpr uint8_t REG_CALIB_42 = 0xE1;  // humidity calib starts at 0xE1 (7 bytes)

// Expected chip ID
static constexpr uint8_t CHIP_ID = 0x60;

// Calibration data
struct CalibData {
    uint16_t dig_T1;
    int16_t dig_T2;
    int16_t dig_T3;
    uint16_t dig_P1;
    int16_t dig_P2;
    int16_t dig_P3;
    int16_t dig_P4;
    int16_t dig_P5;
    int16_t dig_P6;
    int16_t dig_P7;
    int16_t dig_P8;
    int16_t dig_P9;
    uint8_t dig_H1;
    int16_t dig_H2;
    uint8_t dig_H3;
    int16_t dig_H4;
    int16_t dig_H5;
    int8_t dig_H6;
};

namespace {
    i2c_master_bus_handle_t g_bus = nullptr;
    i2c_master_dev_handle_t g_dev = nullptr;
    uint8_t g_address = 0x76;
    CalibData g_calib{};
    bool g_initialized = false;
    bool g_available = false;  // Tracks if sensor is currently responding
    int g_consecutive_failures = 0;
    int32_t g_t_fine = 0;
    Reading g_last_reading{};
    constexpr int kMaxConsecutiveFailures = 3;

    // Read calibration data from the sensor
    bool read_calibration() {
        // Read 26 bytes from 0x88 (temperature, pressure, and dig_H1 calibration)
        uint8_t calib_data[26];
        uint8_t reg = REG_CALIB_00;
        esp_err_t ret = i2c_master_transmit_receive(g_dev, &reg, 1, calib_data, 26, pdMS_TO_TICKS(50));
        if (ret != ESP_OK) {
            ESP_LOGE(TAG, "Failed to read calibration data (0x88): %s", esp_err_to_name(ret));
            return false;
        }
        ESP_LOGD(TAG, "Calib 0x88 raw: %02X %02X %02X %02X %02X %02X %02X %02X %02X %02X %02X %02X %02X %02X %02X %02X %02X %02X %02X %02X %02X %02X %02X %02X %02X %02X",
                 calib_data[0], calib_data[1], calib_data[2], calib_data[3], calib_data[4], calib_data[5],
                 calib_data[6], calib_data[7], calib_data[8], calib_data[9], calib_data[10], calib_data[11],
                 calib_data[12], calib_data[13], calib_data[14], calib_data[15], calib_data[16],
                 calib_data[17], calib_data[18], calib_data[19], calib_data[20], calib_data[21], calib_data[22],
                 calib_data[23], calib_data[24], calib_data[25]);

        g_calib.dig_T1 = (uint16_t)calib_data[1] << 8 | calib_data[0];
        g_calib.dig_T2 = (int16_t)((uint16_t)calib_data[3] << 8 | calib_data[2]);
        g_calib.dig_T3 = (int16_t)((uint16_t)calib_data[5] << 8 | calib_data[4]);
        g_calib.dig_P1 = (uint16_t)calib_data[7] << 8 | calib_data[6];
        g_calib.dig_P2 = (int16_t)((uint16_t)calib_data[9] << 8 | calib_data[8]);
        g_calib.dig_P3 = (int16_t)((uint16_t)calib_data[11] << 8 | calib_data[10]);
        g_calib.dig_P4 = (int16_t)((uint16_t)calib_data[13] << 8 | calib_data[12]);
        g_calib.dig_P5 = (int16_t)((uint16_t)calib_data[15] << 8 | calib_data[14]);
        g_calib.dig_P6 = (int16_t)((uint16_t)calib_data[17] << 8 | calib_data[16]);
        g_calib.dig_P7 = (int16_t)((uint16_t)calib_data[19] << 8 | calib_data[18]);
        g_calib.dig_P8 = (int16_t)((uint16_t)calib_data[21] << 8 | calib_data[20]);
        g_calib.dig_P9 = (int16_t)((uint16_t)calib_data[23] << 8 | calib_data[22]);

        // dig_H1 is at calib_data[25] (last byte of 0x88 block)
        g_calib.dig_H1 = calib_data[25];

        // Read humidity calibration (7 bytes from 0xE1): dig_H2 through dig_H6
        uint8_t hum_calib[7];
        reg = REG_CALIB_26;
        ret = i2c_master_transmit_receive(g_dev, &reg, 1, hum_calib, 7, pdMS_TO_TICKS(50));
        if (ret != ESP_OK) {
            ESP_LOGE(TAG, "Failed to read humidity calibration: %s", esp_err_to_name(ret));
            return false;
        }
        ESP_LOGD(TAG, "Calib 0xE1 raw: %02X %02X %02X %02X %02X %02X %02X",
                 hum_calib[0], hum_calib[1], hum_calib[2], hum_calib[3], hum_calib[4], hum_calib[5], hum_calib[6]);

        // Parse per Bosch BME280 reference driver:
        // hum_calib[0..6] = 0xE1..0xE7 = H2_LSB, H2_MSB, H3, H4_MSB, H4_LSB/H5_LSB, H5_MSB/H4_LSB, H6
        g_calib.dig_H2 = (int16_t)((uint16_t)hum_calib[1] << 8 | hum_calib[0]);
        g_calib.dig_H3 = hum_calib[2];
        // H4: hum_calib[3] is MSB (signed), hum_calib[4] lower 4 bits is LSB
        g_calib.dig_H4 = (int16_t)(((int16_t)(int8_t)hum_calib[3] << 4) | (hum_calib[4] & 0x0F));
        // H5: hum_calib[5] is MSB (signed), hum_calib[4] upper 4 bits is LSB
        g_calib.dig_H5 = (int16_t)(((int16_t)(int8_t)hum_calib[5] << 4) | (hum_calib[4] >> 4));
        // H6: hum_calib[6] (signed 8-bit)
        g_calib.dig_H6 = (int8_t)hum_calib[6];

        ESP_LOGD(TAG, "Calibration: T1=%u T2=%d T3=%d P1=%u H1=%u H2=%d H3=%u H4=%d H5=%d H6=%d",
                 g_calib.dig_T1, g_calib.dig_T2, g_calib.dig_T3, g_calib.dig_P1,
                 g_calib.dig_H1, g_calib.dig_H2, g_calib.dig_H3,
                 g_calib.dig_H4, g_calib.dig_H5, g_calib.dig_H6);
        return true;
    }

    // Compensate temperature (returns in 0.01 deg C, updates t_fine)
    int32_t compensate_temperature(int32_t adc_T) {
        int32_t var1 = ((((adc_T >> 3) - ((int32_t)g_calib.dig_T1 << 1))) * ((int32_t)g_calib.dig_T2)) >> 11;
        int32_t var2 = (((((adc_T >> 4) - ((int32_t)g_calib.dig_T1)) *
                         ((adc_T >> 4) - ((int32_t)g_calib.dig_T1))) >> 12) *
                        ((int32_t)g_calib.dig_T3)) >> 14;
        g_t_fine = var1 + var2;
        int32_t temp_raw = (g_t_fine * 5 + 128) >> 8;
        return temp_raw;  // Temperature in 0.01 deg C
    }

    // Compensate pressure (returns in Pa)
    // Based on Bosch BME280 reference driver 64-bit integer compensation formula
    uint32_t compensate_pressure(int32_t adc_P) {
        int64_t var1 = ((int64_t)g_t_fine) - 128000;
        int64_t var2 = var1 * var1 * (int64_t)g_calib.dig_P6;
        var2 = var2 + ((var1 * (int64_t)g_calib.dig_P5) * 131072);
        var2 = var2 + (((int64_t)g_calib.dig_P4) * 34359738368);
        var1 = ((var1 * var1 * (int64_t)g_calib.dig_P3) / 256) + ((var1 * (int64_t)g_calib.dig_P2) * 4096);
        var1 = (((int64_t)140737488355328 + var1)) * (int64_t)g_calib.dig_P1 / 8589934592;
        if (var1 == 0) return 0;
        int64_t p = 1048576 - adc_P;
        p = ((p * 2147483648 - var2) * 3125) / var1;
        var1 = (((int64_t)g_calib.dig_P9) * (p / 8192) * (p / 8192)) / 33554432;
        var2 = (((int64_t)g_calib.dig_P8) * p) / 524288;
        p = ((p + var1 + var2) / 256) + ((int64_t)g_calib.dig_P7 * 16);
        // Convert Q24.8 to Pa
        p /= 256;
        return (uint32_t)p;  // Pressure in Pa
    }

    // Compensate humidity (returns in 0.01 %RH)
    // Based on Bosch BME280 reference driver integer compensation formula
    uint32_t compensate_humidity(int32_t adc_H) {
        int32_t var1;
        int32_t var2;
        int32_t var3;
        int32_t var4;
        int32_t var5;

        var1 = g_t_fine - 76800;
        var2 = (int32_t)(adc_H * 16384);
        var3 = (int32_t)(((int32_t)g_calib.dig_H4) * 1048576);
        var4 = ((int32_t)g_calib.dig_H5) * var1;
        var5 = (((var2 - var3) - var4) + 16384) / 32768;
        var2 = (var1 * ((int32_t)g_calib.dig_H6)) / 1024;
        var3 = (var1 * ((int32_t)g_calib.dig_H3)) / 2048;
        var4 = ((var2 * (var3 + 32768)) / 1024) + 2097152;
        var2 = ((var4 * ((int32_t)g_calib.dig_H2)) + 8192) / 16384;
        var3 = var5 * var2;
        var4 = ((var3 / 32768) * (var3 / 32768)) / 128;
        var5 = var3 - ((var4 * ((int32_t)g_calib.dig_H1)) / 16);
        var5 = (var5 < 0) ? 0 : var5;
        var5 = (var5 > 419430400) ? 419430400 : var5;
        // Bosch driver returns humidity in Q10.4 format (102400 = 100% RH)
        // Convert to 0.01% RH units (10000 = 100% RH): multiply by 10000/102400 = 25/256
        uint32_t humidity_bosch = (uint32_t)(var5 / 4096);
        uint32_t humidity_final = (humidity_bosch * 25) / 256;
        return humidity_final;  // Convert to 0.01 %RH
    }
}  // namespace

bool begin(i2c_master_bus_handle_t bus, uint8_t address) {
    g_bus = bus;
    g_address = address;

    // Add BME280 as a device on the existing bus
    i2c_device_config_t dev_config = {
        .dev_addr_length = I2C_ADDR_BIT_LEN_7,
        .device_address = g_address,
        .scl_speed_hz = 400000,
    };
    esp_err_t ret = i2c_master_bus_add_device(g_bus, &dev_config, &g_dev);
    if (ret != ESP_OK) {
        ESP_LOGW(TAG, "Failed to add BME280 device at 0x%02X: %s", g_address, esp_err_to_name(ret));
        return false;
    }

    // Read chip ID to verify communication
    uint8_t reg = REG_ID;
    uint8_t chip_id = 0;
    ret = i2c_master_transmit_receive(g_dev, &reg, 1, &chip_id, 1, pdMS_TO_TICKS(50));
    if (ret != ESP_OK) {
        ESP_LOGE(TAG, "Failed to read BME280 chip ID: %s", esp_err_to_name(ret));
        return false;
    }

    if (chip_id != CHIP_ID) {
        ESP_LOGW(TAG, "BME280 not found at 0x%02X (chip ID: 0x%02X, expected 0x%02X)", g_address, chip_id, CHIP_ID);
        return false;
    }

    ESP_LOGI(TAG, "BME280 found at 0x%02X (chip ID: 0x%02X)", g_address, chip_id);

    // Soft reset
    uint8_t reset_cmd[2] = {REG_RESET, 0xB6};
    ret = i2c_master_transmit(g_dev, reset_cmd, 2, pdMS_TO_TICKS(50));
    if (ret != ESP_OK) {
        ESP_LOGE(TAG, "Failed to soft reset BME280: %s", esp_err_to_name(ret));
        return false;
    }
    vTaskDelay(pdMS_TO_TICKS(10));  // Wait for reset

    // Read calibration data
    if (!read_calibration()) {
        return false;
    }

    // Configure sensor: humidity oversampling x1, temperature oversampling x1, pressure oversampling x1
    // Normal mode, standby 0.5ms, filter off
    uint8_t ctrl_hum = 0x01;  // osrs_h = 1
    ret = i2c_master_transmit(g_dev, (uint8_t[]){REG_CTRL_HUM, ctrl_hum}, 2, pdMS_TO_TICKS(50));
    if (ret != ESP_OK) {
        ESP_LOGE(TAG, "Failed to write CTRL_HUM: %s", esp_err_to_name(ret));
        return false;
    }

    uint8_t ctrl_meas = (0x01 << 5) | (0x01 << 2) | 0x03;  // osrs_t=1, osrs_p=1, mode=normal
    ret = i2c_master_transmit(g_dev, (uint8_t[]){REG_CTRL_MEAS, ctrl_meas}, 2, pdMS_TO_TICKS(50));
    if (ret != ESP_OK) {
        ESP_LOGE(TAG, "Failed to write CTRL_MEAS: %s", esp_err_to_name(ret));
        return false;
    }

    uint8_t config = (0x00 << 5) | (0x00 << 2);  // t_sb=0.5ms, filter=off
    ret = i2c_master_transmit(g_dev, (uint8_t[]){REG_CONFIG, config}, 2, pdMS_TO_TICKS(50));
    if (ret != ESP_OK) {
        ESP_LOGE(TAG, "Failed to write CONFIG: %s", esp_err_to_name(ret));
        return false;
    }

    g_initialized = true;
    g_available = true;
    g_consecutive_failures = 0;
    ESP_LOGI(TAG, "BME280 initialized successfully");
    return true;
}

// Internal helper: mark a read failure and disable sensor after too many
static void mark_failure() {
    if (!g_available) return;
    g_consecutive_failures++;
    if (g_consecutive_failures >= kMaxConsecutiveFailures) {
        g_available = false;
        ESP_LOGW(TAG, "BME280 marked unavailable after %d consecutive failures", kMaxConsecutiveFailures);
    }
}

Reading read() {
    Reading result{};
    result.valid = false;

    if (!g_initialized || !g_dev || !g_available) {
        return result;
    }

    // Read 8 bytes: pressure (3), temperature (3), humidity (2)
    uint8_t reg = REG_PRESS_MSB;
    uint8_t data[8];
    esp_err_t ret = i2c_master_transmit_receive(g_dev, &reg, 1, data, 8, pdMS_TO_TICKS(50));
    if (ret != ESP_OK) {
        ESP_LOGW(TAG, "Failed to read BME280 data: %s", esp_err_to_name(ret));
        mark_failure();
        return result;
    }

    // Parse raw values (20-bit for pressure/temperature, 16-bit for humidity)
    int32_t adc_P = ((int32_t)data[0] << 12) | ((int32_t)data[1] << 4) | (data[2] >> 4);
    int32_t adc_T = ((int32_t)data[3] << 12) | ((int32_t)data[4] << 4) | (data[5] >> 4);
    int32_t adc_H = ((int32_t)data[6] << 8) | data[7];

    // Compensate
    int32_t temp_raw = compensate_temperature(adc_T);
    uint32_t press_raw = compensate_pressure(adc_P);
    uint32_t hum_raw = compensate_humidity(adc_H);

    result.temperature_celsius = temp_raw / 100.0;
    result.pressure_hpa = press_raw / 100.0;  // Pa to hPa
    result.humidity_percent = hum_raw / 100.0;
    result.valid = true;
    result.timestamp_us = esp_timer_get_time();

    // Cache the reading
    g_last_reading = result;
    g_consecutive_failures = 0;

    return result;
}

Reading last_reading() {
    return g_last_reading;
}

bool available() {
    return g_initialized && g_available;
}

void reset() {
    if (!g_initialized || !g_dev) return;
    uint8_t reset_cmd[2] = {REG_RESET, 0xB6};
    i2c_master_transmit(g_dev, reset_cmd, 2, pdMS_TO_TICKS(50));
    vTaskDelay(pdMS_TO_TICKS(10));
    g_initialized = false;
    g_available = false;
    g_consecutive_failures = 0;
}

}  // namespace bme280
