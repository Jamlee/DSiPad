cmake_minimum_required(VERSION 3.22)
project(simpad C)

add_library(simpad SHARED uinput.c)
target_link_libraries(simpad log)