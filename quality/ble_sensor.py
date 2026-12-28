"""Emulate a standard heart rate strap and oximeter on Android Emulator's local Netsim."""
from __future__ import annotations

import argparse
import asyncio
from dataclasses import dataclass

from bumble import hci
from bumble.device import Connection, Device
from bumble.gatt import Characteristic, Service
from bumble.transport import open_transport


@dataclass(frozen=True)
class Peripheral:
    name: str
    address: str
    heart: bool
    oxygen: bool
    battery: int | None = None
    loose_contact: bool = False

    def advertisement(self) -> bytes:
        name = self.name.encode("ascii")
        services = (b"\x0d\x18" if self.heart else b"") + (b"\x22\x18" if self.oxygen else b"")
        return (b"\x02\x01\x06" + bytes((len(services) + 1, 3)) + services
                + bytes((len(name) + 1, 9)) + name)


PROFILES = {
    "band": Peripheral("XP Test Band", "EC:56:01:02:03:04", True, True, 83),
    "strap": Peripheral("XP Test Strap", "EC:56:11:12:13:14", True, False, 61),
    "oximeter": Peripheral("XP Test O2", "EC:56:21:22:23:24", False, True, 12),
    "contact": Peripheral("XP Fit Test", "EC:56:31:32:33:34", True, True, loose_contact=True),
}

# 60 bpm, alternating 1000 and 980 ms RR intervals; RMSSD rounds to 20 ms.
HEART = bytes.fromhex("16 3c 00 04 ec 03 00 04 ec 03")
INVALID_CONTACT = bytes.fromhex("04 90")


def measurement(uuid: str, indicate: bool = False, connected: asyncio.Queue[Connection] | None = None) -> Characteristic:
    flags = Characteristic.Properties
    props = flags.INDICATE if indicate else flags.NOTIFY
    value = Characteristic(uuid, props, Characteristic.Permissions(0), b"")

    def subscribed(connection: Connection, notify: bool, indication: bool) -> None:
        print(f"{uuid}: notify={notify} indicate={indication}", flush=True)
        if connected is not None and notify:
            connected.put_nowait(connection)

    value.on("subscription", subscribed)
    return value


async def advertise(profile: Peripheral, duration: int, ready: asyncio.Event,
                    connected: asyncio.Queue[Connection] | None = None) -> None:
    async with await open_transport(f"android-netsim:name={profile.name.replace(' ', '')}") as transport:
        device = Device.with_hci(profile.name, hci.Address(profile.address), transport.source, transport.sink)
        heart = measurement("2A37", connected=connected)
        oxygen = measurement("2A5F", connected=connected if not profile.heart else None)
        spot = measurement("2A5E", True)
        if profile.heart:
            device.add_service(Service("180D", [heart]))
        if profile.oxygen:
            device.add_service(Service("1822", [oxygen, spot]))
        if profile.battery is not None:
            level = Characteristic("2A19", Characteristic.Properties.READ,
                                   Characteristic.Permissions.READABLE, bytes([profile.battery]))
            device.add_service(Service("180F", [level]))
        await device.power_on()
        try:
            await device.start_advertising(auto_restart=True, advertising_data=profile.advertisement())
            print(f"Netsim: {profile.name} {device.random_address}", flush=True)
            ready.set()
            # Deliberately disagree with the heart service, even on the combined band.
            plx = bytes((0, 97, 0, 79, 0))
            for second in range(duration):
                await asyncio.sleep(1)
                if profile.heart:
                    # A single rejected reading follows every valid packet. Also exercise
                    # repeated contact loss while the band's independent PLX service runs.
                    if not profile.loose_contact or second % 12 < 6:
                        await device.notify_subscribers(heart, HEART)
                    await device.notify_subscribers(heart, INVALID_CONTACT)
                if profile.oxygen:
                    await device.notify_subscribers(oxygen, plx)
                    if second % 5 == 0:
                        await device.indicate_subscribers(spot, plx)
        finally:
            await device.power_off()


async def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("profile", choices=PROFILES, nargs="?", default="band")
    parser.add_argument("--seconds", type=int, default=180, choices=range(1, 3601), metavar="1..3600")
    args = parser.parse_args()
    await advertise(PROFILES[args.profile], args.seconds, asyncio.Event())


if __name__ == "__main__":
    asyncio.run(main())
