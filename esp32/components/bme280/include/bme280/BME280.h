/*
   BME280 temperature, humidity, and pressure sensor driver.

   Uses the shared I2C master bus (ESP-IDF v5 API). The bus must be
   initialized before calling begin(). The driver adds itself as a device
   on the existing bus.
*/

#pragma once

#include <driver/i2c_master.h>
#include <cstdint>
#include <cmath>

namespace bme280 {

struct Reading {
    double temperature_celsius = NAN;  // degrees Celsius
    double humidity_percent = NAN;     // relative humidity %
    double pressure_hpa = NAN;         // hPa (mbar)
    bool valid = false;
    int64_t timestamp_us = 0;          // when this reading was taken
};

/* Initialize the BME280 on the given I2C master bus.
   Returns true if the sensor was detected and configured.
   The bus must have been created with i2c_new_master_bus().
   The BME280 address can be 0x76 (SDO low) or 0x77 (SDO high).
   May be called again once available() is false. */
bool begin(i2c_master_bus_handle_t bus, uint8_t address = 0x76);

/* Has the sensor measure once and reads it, about 15 ms. After three failures in a row it is no longer available().
   Returns a Reading with valid=true on success, valid=false on failure. */
Reading read();

/* Get the last successful reading without doing a new I2C transaction.
   Returns a Reading with valid=false if no reading has been taken yet. */
Reading last_reading();

/* Check if the sensor is available (was successfully initialized and responding). */
bool available();

/* Soft reset the sensor. */
void reset();

}  // namespace bme280
