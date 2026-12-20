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
