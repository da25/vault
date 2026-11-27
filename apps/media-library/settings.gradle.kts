rootProject.name = "media-library"

include(
    ":platform:common",
    ":platform:crypto",
    ":platform:persistence",
    ":connectors:http",
    ":connectors:real-debrid",
    ":connectors:tmdb",
    ":features:identity",
    ":features:connections",
    ":features:inventory",
    ":features:identification",
    ":features:media",
    ":features:playback",
    ":features:sync",
    ":app",
)
