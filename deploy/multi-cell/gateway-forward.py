"""Serve a private Unix socket in the gateway pod's network namespace for local load tests."""

import asyncio
import os
import resource
import socket
import sys


async def copy(source, target):
    while data := await source.read(16384):
        target.write(data)
        await target.drain()


async def forward(reader, writer):
    upstream = None
    try:
        server, upstream = await asyncio.open_connection("127.0.0.1", 18082, family=socket.AF_INET)
        tasks = [asyncio.create_task(copy(reader, upstream)), asyncio.create_task(copy(server, writer))]
        await asyncio.wait(tasks, return_when=asyncio.FIRST_COMPLETED)
        for task in tasks:
            task.cancel()
        await asyncio.gather(*tasks, return_exceptions=True)
    except OSError:
        pass
    finally:
        writer.close()
        if upstream is not None:
            upstream.close()


async def run(path):
    done = asyncio.get_running_loop().create_future()
    # The remote relay lives exactly as long as its SSH command's stdin.
    loop = asyncio.get_running_loop()
    loop.add_reader(sys.stdin.fileno(), lambda: None if done.done() else done.set_result(None))
    try:
        async with await asyncio.start_unix_server(forward, path, backlog=256):
            print("BZN_FORWARD_READY", path, flush=True)
            await done
    finally:
        loop.remove_reader(sys.stdin.fileno())
        if os.path.exists(path):
            os.unlink(path)


os.umask(0o077)
_, hard = resource.getrlimit(resource.RLIMIT_NOFILE)
resource.setrlimit(resource.RLIMIT_NOFILE, (hard, hard))
asyncio.run(run(sys.argv[1]))
