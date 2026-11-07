import httpx


def provider(request: httpx.Request) -> httpx.Response:
    path = request.url.path
    if path.endswith("/torrents/info/A"):
        return httpx.Response(
            200,
            json={
                "files": [{"id": 1, "path": "/Film.mkv", "bytes": 9_000_000_000, "selected": 1}],
                "links": ["https://real-debrid.com/d/test"],
            },
        )
    if path.endswith("/unrestrict/link"):
        return httpx.Response(
            200, json={"download": "https://cdn.example.test/film.mkv", "filename": "Film.mkv"}
        )
    raise AssertionError(f"Unexpected upstream request to {path}")


class DeviceProvider:
    """Synthetic device authorization responses."""

    def __init__(self) -> None:
        self.polls = 0

    def __call__(self, request: httpx.Request) -> httpx.Response:
        path = request.url.path
        if path.endswith("/device/code"):
            self.polls = 0
            return httpx.Response(
                200,
                json={
                    "device_code": "fixture-device",
                    "user_code": "FIXTURE",
                    "verification_url": "https://real-debrid.com/device",
                    "expires_in": 60,
                    "interval": 1,
                },
            )
        if path.endswith("/device/credentials"):
            self.polls += 1
            if self.polls == 1:
                return httpx.Response(403)
            return httpx.Response(200, json={"client_id": "fixture", "client_secret": "fixture"})
        if path.endswith("/token"):
            return httpx.Response(
                200,
                json={"access_token": "fixture", "refresh_token": "fixture", "expires_in": 3600},
            )
        if path.endswith("/user"):
            return httpx.Response(200, json={"id": 42, "username": "Fixture account"})
        raise AssertionError(f"Unexpected device authorization request to {path}")
