# ESP32-S3-4848S040 board support: the speaker's tones, a BME280, stubs for what the board does not carry.
idf_component_register(
    SRCS "temperature.cpp" "humidity.cpp" "buzzer.cpp"
    INCLUDE_DIRS "."
    REQUIRES esp_driver_gpio esp_driver_i2s esp_driver_tsens app_config app_openhab bme280 app_display_s3 cjson
)

target_compile_features(${COMPONENT_LIB} PUBLIC cxx_std_20)
