import asyncio
import unittest
import io
import os
import threading
from unittest.mock import patch

import httpx
from PIL import Image
import app as backend

from fastapi import HTTPException
from app import GpuGate


class GpuGateTests(unittest.IsolatedAsyncioTestCase):
    async def test_queue_is_fifo_and_bounded(self):
        gate = GpuGate(wait_seconds=1)
        entered = []
        async def work(name):
            async with gate.slot():
                entered.append(name)
        async with gate.slot():
            a = asyncio.create_task(work("a"))
            await asyncio.sleep(0)
            b = asyncio.create_task(work("b"))
            await asyncio.sleep(0)
            self.assertEqual(gate.admitted, 3)
            with self.assertRaises(HTTPException) as exc:
                async with gate.slot():
                    self.fail("overflow entered GPU")
            self.assertEqual(exc.exception.status_code, 429)
            self.assertEqual(entered, [])
        await asyncio.gather(a, b)
        self.assertEqual(entered, ["a", "b"])
        self.assertEqual(gate.admitted, 0)
        self.assertFalse(gate.lock.locked())

    async def test_timeout_releases_waiter_capacity(self):
        gate = GpuGate(max_waiters=1, wait_seconds=.02)
        async with gate.slot():
            with self.assertRaises(HTTPException) as exc:
                async with gate.slot():
                    self.fail("timed-out request entered GPU")
            self.assertEqual(exc.exception.status_code, 429)
            self.assertEqual(gate.admitted, 1)
        async with gate.slot():
            self.assertEqual(gate.admitted, 1)

    async def test_cancelled_waiter_does_not_leak_slot(self):
        gate = GpuGate(wait_seconds=1)
        async def work():
            async with gate.slot():
                self.fail("cancelled request entered GPU")
        async with gate.slot():
            task = asyncio.create_task(work())
            await asyncio.sleep(0)
            task.cancel()
            with self.assertRaises(asyncio.CancelledError):
                await task
            self.assertEqual(gate.admitted, 1)
        self.assertFalse(gate.lock.locked())
        self.assertEqual(gate.admitted, 0)

    async def test_cancelled_render_keeps_slot_until_thread_exits(self):
        gate = GpuGate()
        entered = threading.Event()
        release = threading.Event()
        def fake_render(*args):
            entered.set()
            if not release.wait(2):
                raise RuntimeError("test render timed out")
            return b"mock PNG"
        async def run():
            async with gate.slot():
                await backend.render_to_completion(None, [], "tops", "flat-lay")
        with patch.object(backend, "render", fake_render):
            task = asyncio.create_task(run())
            try:
                self.assertTrue(await asyncio.to_thread(entered.wait, 1))
                task.cancel()
                await asyncio.sleep(0)
                self.assertTrue(gate.lock.locked())
                self.assertFalse(task.done())
            finally:
                release.set()
                with self.assertRaises(asyncio.CancelledError):
                    await task
            self.assertFalse(gate.lock.locked())
            self.assertEqual(gate.admitted, 0)

    async def test_failure_releases_renderer(self):
        gate = GpuGate()
        with self.assertRaises(ValueError):
            async with gate.slot():
                raise ValueError("render failed")
        async with gate.slot():
            self.assertTrue(gate.lock.locked())
        self.assertEqual(gate.admitted, 0)


class EndpointTests(unittest.IsolatedAsyncioTestCase):
    async def test_authorized_requests_queue_without_parallel_render(self):
        gate = GpuGate(wait_seconds=2)
        backend.app.state.gate = gate
        backend.app.state.pipeline = object()
        key = "x" * 32
        raw = io.BytesIO()
        Image.new("RGB", (16, 16)).save(raw, format="JPEG")
        photo = raw.getvalue()
        release = threading.Event()
        entered = threading.Event()
        render_count = 0
        running = 0
        max_running = 0
        def fake_render(*args):
            nonlocal render_count, running, max_running
            running += 1
            max_running = max(max_running, running)
            render_count += 1
            entered.set()
            try:
                if not release.wait(3):
                    raise RuntimeError("test render timed out")
                return b"mock PNG"
            finally:
                running -= 1
        async with httpx.AsyncClient(transport=httpx.ASGITransport(app=backend.app), base_url="http://test") as client:
            async def submit(secret=key):
                return await client.post("/render", headers={"X-Sway-Key": secret},
                    files={"person": ("person.jpg", photo, "image/jpeg"), "garment": ("garment.jpg", photo, "image/jpeg")},
                    data={"category": "tops", "photo_type": "flat-lay", "sample_consent": "true"})
            with patch.dict(os.environ, {"SWAY_GATEWAY_KEY": key, "SWAY_SAMPLE_ONLY": "true"}), patch.object(backend, "render", fake_render):
                tasks = []
                try:
                    self.assertEqual((await submit("incorrect")).status_code, 401)
                    tasks.append(asyncio.create_task(submit()))
                    self.assertTrue(await asyncio.to_thread(entered.wait, 2))
                    tasks.extend(asyncio.create_task(submit()) for _ in range(2))
                    for _ in range(100):
                        if gate.admitted == 3:
                            break
                        await asyncio.sleep(.01)
                    self.assertEqual(gate.admitted, 3)
                    self.assertEqual((await submit()).status_code, 429)
                finally:
                    release.set()
                    responses = await asyncio.gather(*tasks)
                self.assertEqual([r.status_code for r in responses], [200, 200, 200])
                self.assertEqual(render_count, 3)
                self.assertEqual(max_running, 1)
                self.assertEqual(gate.admitted, 0)


if __name__ == "__main__":
    unittest.main()
