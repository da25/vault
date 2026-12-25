rootProject.name = "media-library"

include(
    ":platform:common",
    ":platform:persistence",
    ":connectors:real-debrid",
    ":connectors:simkl",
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
