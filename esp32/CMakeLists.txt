cmake_minimum_required(VERSION 3.16.0)

# The version stamped into the app descriptor, worked out here rather than left
# to ESP-IDF's own `git describe --dirty`.
#
# The build touches dependencies.lock without changing a byte of it, and a stat
# comparison then reports the tree as modified -- so a release built from a
# clean checkout stamped itself "-dirty" and the archived image disagreed with
# its tag. Refreshing the index first compares content instead of timestamps.
find_package(Git QUIET)
if(GIT_FOUND AND EXISTS ${CMAKE_CURRENT_LIST_DIR}/../.git)   # the repository, a directory above
    execute_process(COMMAND ${GIT_EXECUTABLE} update-index -q --refresh
                    WORKING_DIRECTORY ${CMAKE_CURRENT_LIST_DIR}
                    OUTPUT_QUIET ERROR_QUIET)
    execute_process(COMMAND ${GIT_EXECUTABLE} describe --tags --always --dirty
                    WORKING_DIRECTORY ${CMAKE_CURRENT_LIST_DIR}
                    OUTPUT_VARIABLE OHPANEL_VERSION
                    OUTPUT_STRIP_TRAILING_WHITESPACE ERROR_QUIET)
    if(OHPANEL_VERSION)
        # a tag v0.9.0 shows as 0.9.0, as the release files are named (tools/merge_factory.py)
        string(REGEX REPLACE "^v([0-9])" "\\1" OHPANEL_VERSION "${OHPANEL_VERSION}")
        set(PROJECT_VER "${OHPANEL_VERSION}")
        message(STATUS "Firmware version: ${PROJECT_VER}")
    endif()
endif()

# The board the firmware is for: its hardware (boards/<board>/board, a component of its own) and its
# display backend (boards/<board>/nextion for the NSPanel, the built-in S3 RGB/touch backend for the 4848S040).
if(NOT OHPANEL_BOARD)
    set(OHPANEL_BOARD nspanel)
endif()
# Its variant (tools/variant.py: eu, us), from the PlatformIO environment (tools/variant_cmake.py) or the command
# line (-DOHPANEL_VARIANT=us); the NSPanel EU when neither names one.
if(NOT OHPANEL_VARIANT)
    set(OHPANEL_VARIANT eu)
endif()
# appended: PlatformIO passes the project's src directory in this list too
if(OHPANEL_BOARD STREQUAL "s3-4848s040")
    set(OHPANEL_S3 ON)   # the display backend for an ESP32-S3 with an RGB display, no Nextion
endif()
list(APPEND EXTRA_COMPONENT_DIRS ${CMAKE_CURRENT_LIST_DIR}/boards/${OHPANEL_BOARD}/board)
# abilities.h, what the board can do: for every component
include_directories(${CMAKE_CURRENT_LIST_DIR}/boards/${OHPANEL_BOARD})

include($ENV{IDF_PATH}/tools/cmake/project.cmake)
if(OHPANEL_S3)   # its own: one for both chips would change with every build for the other (and make it a -dirty one)
    idf_build_set_property(DEPENDENCIES_LOCK ${CMAKE_CURRENT_LIST_DIR}/dependencies-s3.lock)
endif()
# This string becomes project_name in the app descriptor, and the OTA handler
# refuses an image whose project_name differs from the running one -- the guard
# against flashing somebody else's firmware, and the firmware of another panel
# variant: "ohpanel" for the NSPanel EU, "ohpanel-us" for the NSPanel US,
# "ohpanel-us-landscape" for the NSPanel US on its side. Never
# rename them: every deployed panel would reject the next update and need a
# cable. (Renamed from "jpanel" once, on 2026-10-06, before any panel ran this
# firmware.)
if(OHPANEL_VARIANT STREQUAL "eu")
    set(OHPANEL_PROJECT ohpanel)
else()
    set(OHPANEL_PROJECT ohpanel-${OHPANEL_VARIANT})
endif()
project(${OHPANEL_PROJECT})

# Link-time optimisation for the firmware's own components (not ESP-IDF's: its linker fragments place code in IRAM
# by section, which LTO's renaming would undo). Split into a file per page or route group, they lost the inlining
# across functions a single file had; LTO brings it back. Fat objects: the archives keep ordinary code too, so a
# link without LTO (and the archive index) still works.
foreach(component app_config app_display app_display_s3 app_net app_openhab app_store app_files app_web nextion nextion_protocol panel qrcodegen sound board src main)
    if(TARGET __idf_${component})
        if(OHPANEL_S3 OR NOT component MATCHES "^(app_display_s3|app_files)$")   # else without a source
            target_compile_options(__idf_${component} PRIVATE -flto=auto -ffat-lto-objects)
        endif()
    endif()
endforeach()
target_link_options(${CMAKE_PROJECT_NAME}.elf PRIVATE -flto=auto)
