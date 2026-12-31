rootProject.name = "media-library"

include(
    ":platform:infrastructure",
    ":platform:persistence",
    ":connectors:tmdb",
    ":app",
)
