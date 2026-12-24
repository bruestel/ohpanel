/*
   BME280 humidity sensor on the ESP32-S3-4848S040 (optional hardware).

   Shares the I2C bus with the GT911 touchscreen controller.
   The BME280 is optional hardware; if not present, readings are NAN.
*/

#pragma once

#include <cstdint>

namespace humidity {

/* Sets up the BME280 on the shared I2C bus. False if not available.
   Note: The actual initialization is done by temperature::begin() since
   they share the same sensor. */
bool begin();

/* Call from the main loop; samples every 30 seconds, reports every minute. */
void tick(int64_t now_us);

/* Humidity in percent relative humidity; NAN if unavailable. */
double percent();

/* True if the sensor is available and has a valid reading. */
bool available();

}  // namespace humidity