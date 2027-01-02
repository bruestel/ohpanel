/*
   ESP32-S3-4848S040 (Guition, Sunton, JCZN), a 4.0" 480x480 panel.

   Pin map from the ESPHome guition-esp32-s3-4848s040 board description:
   16 MB flash, 8 MB octal PSRAM, ST7701S RGB display driven through a
   bit-banged 3-wire SPI init port, GT911 capacitive touch on I2C.
*/

#pragma once

#include <driver/gpio.h>
#include <esp_system.h>
#include <freertos/FreeRTOS.h>
#include <freertos/task.h>

#include "abilities.h"

namespace board {

/* Not fitted on the base 4848S040 board; kept as sentinels so shared code can
   remain source compatible (abilities.h: what is not there). */
constexpr gpio_num_t PIN_KEY1 = GPIO_NUM_NC;
constexpr gpio_num_t PIN_KEY2 = GPIO_NUM_NC;
constexpr gpio_num_t PIN_DISPLAY_POWER = GPIO_NUM_NC;
constexpr gpio_num_t PIN_DISPLAY_RX = GPIO_NUM_NC;
constexpr gpio_num_t PIN_DISPLAY_TX = GPIO_NUM_NC;
constexpr gpio_num_t PIN_NTC = GPIO_NUM_NC;

/* The relay module's connector (H1). The same three lines go to the amplifier for the speaker instead (NS4168: data,
   word select, bit clock) once R21-R23 are bridged, so it is relays or sound. */
constexpr gpio_num_t PIN_RELAY1 = GPIO_NUM_40;
constexpr gpio_num_t PIN_RELAY2 = GPIO_NUM_2;
constexpr gpio_num_t PIN_RELAY3 = GPIO_NUM_1;
constexpr gpio_num_t PIN_SPEAKER_DATA = GPIO_NUM_40;
constexpr gpio_num_t PIN_SPEAKER_WS = GPIO_NUM_2;
constexpr gpio_num_t PIN_SPEAKER_BCLK = GPIO_NUM_1;

/* ST7701S 3-wire SPI init: CS, SCLK, MOSI (SDA). */
constexpr gpio_num_t PIN_LCD_SPI_CS = GPIO_NUM_39;
constexpr gpio_num_t PIN_LCD_SPI_CLK = GPIO_NUM_48;
constexpr gpio_num_t PIN_LCD_SPI_MOSI = GPIO_NUM_47;

/* ST7701S RGB interface. DE, HSYNC, VSYNC, PCLK. */
constexpr gpio_num_t PIN_LCD_DE = GPIO_NUM_18;
constexpr gpio_num_t PIN_LCD_HSYNC = GPIO_NUM_16;
constexpr gpio_num_t PIN_LCD_VSYNC = GPIO_NUM_17;
constexpr gpio_num_t PIN_LCD_PCLK = GPIO_NUM_21;

/* RGB data pins in LCD data-bit order: red 0..4, green 0..5, blue 0..4. */
constexpr gpio_num_t PIN_LCD_R0 = GPIO_NUM_11;
constexpr gpio_num_t PIN_LCD_R1 = GPIO_NUM_12;
constexpr gpio_num_t PIN_LCD_R2 = GPIO_NUM_13;
constexpr gpio_num_t PIN_LCD_R3 = GPIO_NUM_14;
constexpr gpio_num_t PIN_LCD_R4 = GPIO_NUM_0;
constexpr gpio_num_t PIN_LCD_G0 = GPIO_NUM_8;
constexpr gpio_num_t PIN_LCD_G1 = GPIO_NUM_20;
constexpr gpio_num_t PIN_LCD_G2 = GPIO_NUM_3;
constexpr gpio_num_t PIN_LCD_G3 = GPIO_NUM_46;
constexpr gpio_num_t PIN_LCD_G4 = GPIO_NUM_9;
constexpr gpio_num_t PIN_LCD_G5 = GPIO_NUM_10;
constexpr gpio_num_t PIN_LCD_B0 = GPIO_NUM_4;
constexpr gpio_num_t PIN_LCD_B1 = GPIO_NUM_5;
constexpr gpio_num_t PIN_LCD_B2 = GPIO_NUM_6;
constexpr gpio_num_t PIN_LCD_B3 = GPIO_NUM_7;
constexpr gpio_num_t PIN_LCD_B4 = GPIO_NUM_15;

/* Backlight, active high (PWM). */
constexpr gpio_num_t PIN_LCD_BACKLIGHT = GPIO_NUM_38;

/* GT911 capacitive touch I2C. */
constexpr gpio_num_t PIN_TOUCH_SDA = GPIO_NUM_19;
constexpr gpio_num_t PIN_TOUCH_SCL = GPIO_NUM_45;
constexpr gpio_num_t PIN_TOUCH_INT = GPIO_NUM_NC;
constexpr gpio_num_t PIN_TOUCH_RESET = GPIO_NUM_NC;

inline void init() {
  /* All panel and touch control is owned by the S3 display backend. */
}

inline bool key_pressed(gpio_num_t) { return false; }
inline void display_power(bool) {}

}  // namespace board
