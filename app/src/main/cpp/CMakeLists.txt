cmake_minimum_required(VERSION 3.22.1)
project("gdlauncher_discord")

find_package(discord_partner_sdk REQUIRED CONFIG)

add_library(
    gdlauncher_discord
    SHARED
    discord_bridge.cpp
)

find_library(log-lib log)

target_link_libraries(
    gdlauncher_discord
    PRIVATE
        discord_partner_sdk::discord_partner_sdk
        ${log-lib}
)
