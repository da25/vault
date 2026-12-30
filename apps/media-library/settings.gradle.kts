rootProject.name = "media-library"

include(
    ":platform:infrastructure",
    ":platform:persistence",
    ":connectors:real-debrid",
    ":connectors:simkl",
    ":connectors:tmdb",
    ":features:catalog",
    ":features:identity",
    ":features:connections",
    ":features:inventory",
    ":features:identification",
    ":features:library",
    ":features:watchlist",
    ":features:playback",
    ":features:sync",
    ":app",
)
