cmake_minimum_required(VERSION 3.22.1)
project(exguard LANGUAGES C CXX)

set(CMAKE_C_STANDARD 11)
set(CMAKE_CXX_STANDARD 17)

# micro-ecc (BSD-2-Clause): P-256 ECDSA verify only.
add_library(uecc STATIC third_party/uecc/uECC.c)
target_include_directories(uecc PUBLIC third_party/uecc)
target_compile_definitions(uecc PUBLIC
    uECC_SUPPORTS_secp160r1=0
    uECC_SUPPORTS_secp192r1=0
    uECC_SUPPORTS_secp224r1=0
    uECC_SUPPORTS_secp256k1=0
    uECC_SUPPORT_COMPRESSED_POINT=0
    uECC_OPTIMIZATION_LEVEL=2
)
target_compile_options(uecc PRIVATE -Os -fvisibility=hidden -ffunction-sections -fdata-sections)

add_library(exguard SHARED
    native_guard.cpp
    license_core.c
    sha256.c
)
target_link_libraries(exguard PRIVATE uecc)
target_compile_options(exguard PRIVATE
    -Os
    -fvisibility=hidden
    -fvisibility-inlines-hidden
    -ffunction-sections
    -fdata-sections
    -fstack-protector-strong
    -fno-exceptions
    -fno-rtti
)
target_link_options(exguard PRIVATE
    -Wl,--gc-sections
    -Wl,--build-id=none
    -Wl,--exclude-libs,ALL
    -s
)
