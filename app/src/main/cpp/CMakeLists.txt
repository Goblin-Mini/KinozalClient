cmake_minimum_required(VERSION 3.22.1)
project(ktvguard)

add_library(ktvguard SHARED signature_guard.cpp)

# Additional Plus runtime guard. Keep ktvguard intact as the independent
# startup signer check; mrv adds a per-process challenge-response layer.
add_library(mrv SHARED mrv_guard.cpp)

find_library(log-lib log)
target_link_libraries(ktvguard ${log-lib})
target_compile_features(ktvguard PRIVATE cxx_std_17)
target_compile_options(ktvguard PRIVATE -fvisibility=hidden -fstack-protector-strong)
target_link_libraries(mrv ${log-lib})
target_compile_features(mrv PRIVATE cxx_std_17)
target_compile_options(mrv PRIVATE -fvisibility=hidden -fstack-protector-strong)
