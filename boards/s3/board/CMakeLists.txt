# ESP32-S3-4848S040 board support: capability-gated stubs for hardware the
# base board does not carry (relays, front buttons, NTC, buzzer).
idf_component_register(
    SRCS "temperature.cpp" "buzzer.cpp"
    INCLUDE_DIRS "."
    REQUIRES esp_driver_gpio app_config app_openhab
)

target_compile_features(${COMPONENT_LIB} PUBLIC cxx_std_20)
