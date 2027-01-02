/* BME280 temperature sensor on the ESP32-S3-4848S040 (optional hardware). */
#pragma once

#include <cstdint>

namespace temperature {

/* Sets up the BME280 on the shared I2C bus. False if not available. */
bool begin();

/* Call from the main loop; samples every 30 seconds, reports every minute. */
void tick(int64_t now_us);

/* Corrected by the offset; NAN until the first reading or without a sensor. */
double celsius();

/* As measured, without the offset -- for working out the offset. */
double raw_celsius();

/* True if the sensor is available and has a valid reading. */
bool available();

/* The chip's own temperature (the ESP32-S3's internal sensor), not the room's; NAN if it cannot be read. */
double chip_celsius();

}  // namespace temperature
