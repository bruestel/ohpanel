idf_component_register(
    SRCS "bme280.cpp"
    INCLUDE_DIRS "include"
    REQUIRES esp_driver_i2c esp_timer
)

target_compile_features(${COMPONENT_LIB} PUBLIC cxx_std_20)
