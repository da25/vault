from typing import Literal

from pydantic import BaseModel

BASE = "https://api.themoviedb.org/3"
IMAGE = "https://image.tmdb.org/t/p"


class Video(BaseModel):
    key: str
    site: str
    type: str
    official: bool = False
    iso_639_1: str | None = None


class Videos(BaseModel):
    results: list[Video]


class Artwork(BaseModel):
    url: str
    lang: str | None = None
    likes: int = 0


class ArtResponse(BaseModel):
    moviethumb: list[Artwork] = []


def image_url(path: str | None, size: Literal["w500", "w1280"]) -> str | None:
    return f"{IMAGE}/{size}{path}" if path and path.startswith("/") and not path.startswith("//") else None
