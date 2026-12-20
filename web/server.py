"""Single-process, ephemeral live shares. Run behind a TLS proxy."""
import asyncio
import os
import secrets
import sys
import time
from collections import deque
from pathlib import Path

from aiohttp import web

TTL = 120
LIMITS = {"lat": (-90, 90), "lon": (-180, 180), "speed": (0, 500),
          "altitude": (-1000, 10000), "bpm": (0, 300), "pushRate": (0, 500)}
HEADERS = {"Cache-Control": "no-store", "Referrer-Policy": "no-referrer",
           "X-Frame-Options": "DENY", "X-Content-Type-Options": "nosniff"}


def application(key, page):
    if len(key) < 32 or not key.isascii():
        raise ValueError("Use a random ASCII creation key of at least 32 characters")
    shares = {}

    def expire():
        now = time.monotonic()
        for owner, (_, points, updated) in list(shares.items()):
            if now - updated >= TTL:
                del shares[owner]

    async def cleanup(app):
        async def sweep():
            while True:
                await asyncio.sleep(1)
                expire()
        task = asyncio.create_task(sweep())
        yield
        task.cancel()
        await asyncio.gather(task, return_exceptions=True)

    async def watch(request):
        return web.Response(text=page, content_type="text/html", headers=HEADERS)

    async def api(request):
        auth = request.headers.get("Authorization", "")
        if not auth.startswith("Bearer ") or not auth.isascii():
            raise web.HTTPUnauthorized()
        token = auth[7:]
        method = request.method
        if method == "PUT":
            try:
                point = await request.json()
                if not isinstance(point, dict) or not {"lat", "lon"} <= point.keys():
                    raise ValueError
                for name, value in point.items():
                    low, high = LIMITS[name]
                    if type(value) not in (int, float) or not low <= value <= high:
                        raise ValueError
            except (KeyError, ValueError, RecursionError):
                raise web.HTTPBadRequest()

        expire()
        now = time.monotonic()
        if method == "POST":
            if not secrets.compare_digest(token, key):
                raise web.HTTPUnauthorized()
            if len(shares) >= 16:
                raise web.HTTPServiceUnavailable()
            owner, viewer = (secrets.token_urlsafe(32) for _ in range(2))
            shares[owner] = viewer, deque(maxlen=7200), now
            return web.json_response({"owner": owner, "viewer": viewer}, headers=HEADERS)
        if method == "GET":
            for viewer, points, updated in shares.values():
                if secrets.compare_digest(token, viewer):
                    return web.json_response({"points": list(points), "age": now - updated},
                                             headers=HEADERS)
        elif token in shares:
            if method == "DELETE":
                del shares[token]
            else:
                viewer, points, updated = shares[token]
                points.append(point)
                shares[token] = viewer, points, now
            return web.Response(status=204, headers=HEADERS)
        raise web.HTTPNotFound()

    app = web.Application(client_max_size=1024)
    app.cleanup_ctx.append(cleanup)
    app.router.add_get("/watch", watch)
    for method in ("POST", "GET", "PUT", "DELETE"):
        app.router.add_route(method, "/share", api)
    return app


if __name__ == "__main__":
    key = (Path(os.environ["CREDENTIALS_DIRECTORY"]) / "key").read_text().strip()
    web.run_app(application(key, Path(sys.argv[1]).read_text()),
                host="127.0.0.1", port=int(sys.argv[2]), access_log=None)
