# Minimal header-only package config for MSYS2's cxxopts (no upstream CMake config)
if(NOT TARGET cxxopts::cxxopts)
  add_library(cxxopts::cxxopts INTERFACE IMPORTED)
  set_target_properties(cxxopts::cxxopts PROPERTIES
    INTERFACE_INCLUDE_DIRECTORIES "D:/Compiler/MSYS2/ucrt64/include")
endif()
