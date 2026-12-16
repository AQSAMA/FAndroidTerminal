cmake_minimum_required(VERSION 3.22.1)
project(fandroid_pty C)

# Keep the pinned Termux snapshot pristine. Patch a separate source per ABI
# and rebuild on edits to either input, including in incremental Studio builds.
get_filename_component(repo "${CMAKE_CURRENT_SOURCE_DIR}/../../../../.." ABSOLUTE)
set(pty_source "${repo}/third_party/termux-pty/termux.c")
set(pty_patch "${repo}/patches/termux-pty-lifecycle.patch")
set(pty_output "${CMAKE_CURRENT_BINARY_DIR}/termux.c")
find_program(patch_tool NAMES patch NO_CMAKE_FIND_ROOT_PATH REQUIRED)
set_property(DIRECTORY APPEND PROPERTY CMAKE_CONFIGURE_DEPENDS "${pty_source}" "${pty_patch}")
execute_process(COMMAND "${patch_tool}" -s -f -o "${pty_output}" "${pty_source}" -i "${pty_patch}"
    COMMAND_ERROR_IS_FATAL ANY)
add_library(termux SHARED "${pty_output}")
target_compile_definitions(termux PRIVATE _GNU_SOURCE)

add_library(chroot SHARED chroot.c)
add_library(guest_reader SHARED read_only.c)
foreach(native_target IN ITEMS termux chroot guest_reader)
    target_compile_options(${native_target} PRIVATE -Wall -Wextra)
    target_link_options(${native_target} PRIVATE "-Wl,-z,max-page-size=16384")
endforeach()
