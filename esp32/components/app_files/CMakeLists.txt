# Files of one's own on the board's "files" partition (boards/s3-4848s040/partitions.csv); the NSPanel has none.
set(FILES_SRCS)
if(OHPANEL_S3)
    list(APPEND FILES_SRCS "src/Files.cpp")
endif()

idf_component_register(
    SRCS ${FILES_SRCS}
    INCLUDE_DIRS "include"
    REQUIRES fatfs wear_levelling esp_partition esp_rom
)

if(OHPANEL_S3)
    target_compile_features(${COMPONENT_LIB} PUBLIC cxx_std_20)
endif()
