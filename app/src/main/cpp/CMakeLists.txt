cmake_minimum_required(VERSION 3.22.1)

project(omnimath_graph_engine LANGUAGES CXX)

add_library(graph_engine SHARED
        GraphEngine.cpp)

target_compile_features(graph_engine PRIVATE cxx_std_17)
target_compile_options(graph_engine PRIVATE
        -Wall
        -Wextra
        -Wconversion
        -Wshadow
        -ffp-contract=fast
        $<$<OR:$<CONFIG:Release>,$<CONFIG:RelWithDebInfo>>:-O3>
        $<$<OR:$<CONFIG:Release>,$<CONFIG:RelWithDebInfo>>:-fno-math-errno>)

# JNIEXPORT keeps the entry points visible while implementation details remain
# local to the shared object.
set_target_properties(graph_engine PROPERTIES
        CXX_VISIBILITY_PRESET hidden
        VISIBILITY_INLINES_HIDDEN YES)
