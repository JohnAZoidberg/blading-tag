"""Single-process, ephemeral live shares. Run behind a TLS proxy."""
import asyncio
import os
import json
import secrets
import sys
import time
from collections import deque
from pathlib import Path

from aiohttp import web

TTL = 120
LIMITS = {"lat": (-90, 90), "lon": (-180, 180), "speed": (0, 500),
          "altitude": (-1000, 10000), "bpm": (0, 300), "pushRate": (0, 500), "cadence": (0, 500)}
HEADERS = {"Cache-Control": "no-store", "Referrer-Policy": "no-referrer",
           "X-Frame-Options": "DENY", "X-Content-Type-Options": "nosniff"}


def validate(point):
    if not isinstance(point, dict) or not {"lat", "lon"} <= point.keys():
        raise ValueError
    if ("unit" in point) != ("cadence" in point):
        raise ValueError
    for name, value in point.items():
        if name == "unit" and value in ("rpm", "pushes/min", "steps/min", "cycles/min"):
            continue
        low, high = LIMITS[name]
        if type(value) not in (int, float) or not low <= value <= high:
            raise ValueError


def application(key, page, assets=None):
    if len(key) < 32 or not key.isascii():
        raise ValueError("Use a random ASCII creation key of at least 32 characters")
    shares = {}

    def expire():
        now = time.monotonic()
        for owner, (_, points, updated, saved) in list(shares.items()):
            if now - updated >= (3600 if saved else TTL):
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
        saved = False
        points = deque(maxlen=7200)
        if method == "POST" and not secrets.compare_digest(token, key):
            raise web.HTTPUnauthorized()
        try:
            if method == "PUT":
                if not request.content_length or request.content_length > 1024:
                    raise ValueError
                point = json.loads(await request.read())
                validate(point)
            elif method == "POST" and request.can_read_body:
                route = json.loads(await request.read())
                if not isinstance(route, list) or not 1 <= len(route) <= 7200:
                    raise ValueError
                for point in route:
                    validate(point)
                    if len(point) != 2:
                        raise ValueError
                    points.append(point)
                saved = True
        except (KeyError, ValueError, RecursionError):
            raise web.HTTPBadRequest()
        expire()
        now = time.monotonic()
        if method == "POST":
            if len(shares) >= 16:
                raise web.HTTPServiceUnavailable()
            owner, viewer = (secrets.token_urlsafe(32) for _ in range(2))
            shares[owner] = viewer, points, now, saved
            return web.json_response({"owner": owner, "viewer": viewer}, headers=HEADERS)
        if method == "GET":
            for viewer, points, updated, saved in shares.values():
                if secrets.compare_digest(token, viewer):
                    return web.json_response({"points": list(points), "age": now - updated, "saved": saved},
                                             headers=HEADERS)
        elif token in shares:
            if method == "HEAD":
                return web.Response(headers=HEADERS)
            if method == "DELETE":
                del shares[token]
            else:
                viewer, points, updated, saved = shares[token]
                if saved:
                    raise web.HTTPForbidden()
                points.append(point)
                shares[token] = viewer, points, now, False
            return web.Response(status=204, headers=HEADERS)
        raise web.HTTPNotFound()

    app = web.Application(client_max_size=512 * 1024)
    if assets:
        app.router.add_static("/leaflet/", assets)
    app.cleanup_ctx.append(cleanup)
    app.router.add_get("/watch", watch)
    for method in ("POST", "GET", "PUT", "DELETE", "HEAD"):
        app.router.add_route(method, "/share", api)
    return app


if __name__ == "__main__":
    key = (Path(os.environ["CREDENTIALS_DIRECTORY"]) / "key").read_text().strip()
    web.run_app(application(key, Path(sys.argv[1]).read_text(), sys.argv[2]),
                host="127.0.0.1", port=int(sys.argv[3]), access_log=None)
