"""Run BluetoothFlowTest with one or two virtual accessories on an isolated Android Emulator."""
from __future__ import annotations

import argparse
import asyncio

from ble_sensor import PROFILES, advertise
from bumble.device import Connection
from emulator import emulator, install, run_tests

CASES: dict[str, tuple[str, ...]] = {name: (name,) for name in PROFILES}
CASES["pair"] = ("strap", "oximeter")
CASES["reconnect"] = CASES["pair"]


async def interrupt(links: dict[str, asyncio.Queue[Connection]]) -> None:
    """Keep one live sensor running while the other loses its GATT connection."""
    first = {name: await queue.get() for name, queue in links.items()}
    for name, connection in first.items():
        # Give Android time to receive several readings before each disconnect.
        await asyncio.sleep(6)
        print(f"Disconnecting {name}", flush=True)
        await connection.disconnect()
        await links[name].get()
        print(f"Reconnected {name}", flush=True)


async def check(target: list[str], profile: str, coverage: bool) -> None:
    async with asyncio.TaskGroup() as group:
        accessories: list[asyncio.Task[None]] = []
        links: dict[str, asyncio.Queue[Connection]] = {}
        for sensor in CASES[profile]:
            ready = asyncio.Event()
            if profile == "reconnect":
                links[sensor] = asyncio.Queue()
            accessories.append(group.create_task(advertise(PROFILES[sensor], 180, ready, links.get(sensor))))
            await asyncio.wait_for(ready.wait(), 15)
        if links:
            accessories.append(group.create_task(interrupt(links)))
        try:
            await asyncio.to_thread(run_tests, target, "BluetoothFlowTest", coverage, f"ble-{profile}", profile)
        finally:
            for accessory in accessories:
                accessory.cancel()


async def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--profile", choices=CASES)
    parser.add_argument("--coverage", action="store_true", help="Add execution data to a matching device run")
    args = parser.parse_args()
    target = emulator(args.serial, only=True)
    install(target)
    for profile in [args.profile] if args.profile else CASES:
        await check(target, profile, args.coverage)


if __name__ == "__main__":
    asyncio.run(main())
