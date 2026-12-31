rootProject.name = "media-library"

include(
    ":platform:infrastructure",
    ":platform:persistence",
    ":connectors:simkl",
    ":connectors:tmdb",
    ":features:catalog",
    ":features:identity",
    ":features:connections",
    ":features:inventory",
    ":app",
)
