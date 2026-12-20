import unittest
from unittest.mock import patch

from aiohttp.test_utils import AioHTTPTestCase
from server import application


def auth(token):
    return {"Authorization": "Bearer " + token}


class Sharing(AioHTTPTestCase):
    async def get_application(self):
        return application("a" * 64, "viewer")

    async def test_lifecycle(self):
        path = "/share"
        self.assertEqual((await self.client.post(path)).status, 401)
        for expire in (False, True):
            result = await self.client.post(path, headers=auth("a" * 64))
            tokens = await result.json()
            owner, viewer = auth(tokens["owner"]), auth(tokens["viewer"])
            point = {"lat": 25, "lon": 121, "speed": 2}
            put = self.client.put
            self.assertEqual((await put(path, headers=viewer, json=point)).status, 404)
            self.assertEqual((await put(path, headers=owner, json=dict(point, name="private"))).status, 400)
            self.assertEqual((await put(path, headers=owner, json=point)).status, 204)
            self.assertEqual((await self.client.delete(path, headers=viewer)).status, 404)
            read = await self.client.get(path, headers=viewer)
            self.assertEqual((await read.json())["points"], [point])
            if expire:
                with patch("server.TTL", 0):
                    self.assertEqual((await self.client.get(path, headers=viewer)).status, 404)
            else:
                self.assertEqual((await self.client.delete(path, headers=owner)).status, 204)
            self.assertEqual((await self.client.get(path, headers=viewer)).status, 404)
            self.assertEqual((await put(path, headers=owner, json=point)).status, 404)

    async def test_saved_route(self):
        route = [{"lat": 25, "lon": 121}] * 200
        create = auth("a" * 64)
        for bad in ([], [{"lat": 25, "lon": 121, "bpm": 70}], route * 37):
            self.assertEqual((await self.client.post("/share", headers=create, json=bad)).status, 400)
        response = await self.client.post("/share", headers=create, json=route)
        tokens = await response.json()
        owner, viewer = auth(tokens["owner"]), auth(tokens["viewer"])
        self.assertEqual((await self.client.head("/share", headers=owner)).status, 200)
        self.assertEqual((await self.client.put("/share", headers=owner, json=route[0])).status, 403)
        with patch("server.TTL", 0):
            read = await self.client.get("/share", headers=viewer)
            self.assertEqual((await read.json())["points"], route)
        self.assertEqual((await self.client.delete("/share", headers=owner)).status, 204)

    async def test_metrics(self):
        tokens = await (await self.client.post("/share", headers=auth("a" * 64))).json()
        owner = auth(tokens["owner"])
        point = dict(lat=25, lon=121, cadence=62, unit="rpm", bpm=134)
        for bad in (dict(point, unit="name"), dict(point, bpm=301), dict(point, lat=float("nan"))):
            self.assertEqual((await self.client.put("/share", headers=owner, json=bad)).status, 400)
        self.assertEqual((await self.client.put("/share", headers=owner, json=point)).status, 204)
        read = await self.client.get("/share", headers=auth(tokens["viewer"]))
        self.assertEqual((await read.json())["points"], [point])
