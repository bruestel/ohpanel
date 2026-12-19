# CMake script to generate s3_assets.bin.S assembly file
# This is executed at configure time using cmake -P

cmake_minimum_required(VERSION 3.16)

# Get the paths from CMake arguments
set(S3_BIN_ABS "@S3_BIN_ABS@")
set(S3_ASM_ABS "@S3_ASM_ABS@")

# Use configure_file to generate the Python script with paths substituted
configure_file(
    "${CMAKE_CURRENT_LIST_DIR}/generate_s3_assets.py.in"
    "${CMAKE_CURRENT_BINARY_DIR}/gen_s3_assets.py"
    @ONLY
)

# Execute Python script
execute_process(
    COMMAND python "${CMAKE_CURRENT_BINARY_DIR}/gen_s3_assets.py"
    WORKING_DIRECTORY "@CMAKE_CURRENT_LIST_DIR@"
    RESULT_VARIABLE PY_RESULT
    OUTPUT_VARIABLE PY_OUTPUT
    ERROR_VARIABLE PY_ERROR
)

if(PY_RESULT)
    message(FATAL_ERROR "Failed to generate s3_assets.bin.S: ${PY_ERROR}")
endif()

message(STATUS "Successfully generated s3_assets.bin.S")