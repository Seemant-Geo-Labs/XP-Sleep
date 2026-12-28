"""Check the virtual peripherals and their lifecycle without opening a Bluetooth transport."""
from __future__ import annotations

import asyncio
import io
import runpy
import sys
from contextlib import redirect_stdout
from unittest import IsolatedAsyncioTestCase, TestCase
from unittest.mock import AsyncMock, MagicMock, call, patch

import ble_sensor as sensor
import ble_test as suite
from bumble.device import Connection, Device
from bumble.gatt import Characteristic


class SensorTest(IsolatedAsyncioTestCase):
    def setUp(self) -> None:
        self.enterContext(redirect_stdout(io.StringIO()))

    async def test_characteristic_sends_the_connection_only_on_notification_subscription(self) -> None:
        queue: asyncio.Queue[Connection] = asyncio.Queue()
        connection = MagicMock(spec=Connection)
        pulse = sensor.measurement("2A37", connected=queue)
        oxygen = sensor.measurement("2A5F")
        spot = sensor.measurement("2A5E", True)
        self.assertEqual(Characteristic.Properties.NOTIFY, pulse.properties)
        self.assertEqual(Characteristic.Properties.INDICATE, spot.properties)
        pulse.emit("subscription", connection, False, False)
        oxygen.emit("subscription", connection, True, False)
        self.assertTrue(queue.empty())
        pulse.emit("subscription", connection, True, False)
        self.assertIs(connection, queue.get_nowait())

    async def test_service_lists_and_packets_match_the_advertisements(self) -> None:
        for key, profile in sensor.PROFILES.items():
            with self.subTest(key):
                await self.check_service(profile)

    async def check_service(self, profile: sensor.Peripheral) -> None:
        device = MagicMock(spec=Device, random_address=profile.address)
        ready = asyncio.Event()
        with (patch.object(sensor, "open_transport", return_value=MagicMock()) as start,
              patch.object(Device, "with_hci", return_value=device), patch("asyncio.sleep", new_callable=AsyncMock)):
            await sensor.advertise(profile, 13, ready)
        self.assertTrue(ready.is_set())
        start.assert_awaited_once_with("android-netsim:name=" + profile.name.replace(" ", ""))
        advertisement = profile.advertisement()
        self.assertLessEqual(len(advertisement), 31)
        self.assertIn(profile.name.encode("ascii"), advertisement)
        self.assertEqual(profile.heart, b"\x0d\x18" in advertisement)
        self.assertEqual(profile.oxygen, b"\x22\x18" in advertisement)
        device.start_advertising.assert_awaited_once_with(auto_restart=True, advertising_data=advertisement)
        services = [args.args[0] for args in device.add_service.call_args_list]
        self.assertEqual(int(profile.heart) + int(profile.oxygen) + int(profile.battery is not None), len(services))
        if profile.battery is not None:
            characteristic, = services[-1].characteristics
            self.assertEqual(Characteristic.Properties.READ, characteristic.properties)
            self.assertEqual(Characteristic.Permissions.READABLE, characteristic.permissions)
            self.assertEqual(bytes([profile.battery]), characteristic.value)
        readings = [args.args[1] for args in device.notify_subscribers.await_args_list]
        plx = bytes((0, 97, 0, 79, 0))
        self.assertEqual((7 if profile.loose_contact else 13) * profile.heart, readings.count(sensor.HEART))
        self.assertEqual(13 * profile.heart, readings.count(sensor.INVALID_CONTACT))
        self.assertEqual(13 * profile.oxygen, readings.count(plx))
        self.assertEqual([plx] * (3 * profile.oxygen), [c.args[1] for c in device.indicate_subscribers.await_args_list])
        if profile.loose_contact:
            valid = [sensor.HEART, sensor.INVALID_CONTACT, plx]
            self.assertEqual(valid * 6 + [sensor.INVALID_CONTACT, plx] * 6 + valid, readings)
        device.power_off.assert_awaited_once()

    async def test_cancelling_the_fixture_powers_down_the_controller(self) -> None:
        device = MagicMock(spec=Device, random_address=sensor.PROFILES["strap"].address)
        ready = asyncio.Event()
        with (patch.object(sensor, "open_transport", return_value=MagicMock()),
              patch.object(Device, "with_hci", return_value=device)):
            task = asyncio.create_task(sensor.advertise(sensor.PROFILES["strap"], 30, ready))
            await asyncio.wait_for(ready.wait(), 1)
            task.cancel()
            with self.assertRaises(asyncio.CancelledError):
                await task
        device.power_off.assert_awaited_once()

    async def test_interrupt_reconnects_one_sensor_before_dropping_the_other(self) -> None:
        links: dict[str, asyncio.Queue[Connection]] = {"a": asyncio.Queue(), "b": asyncio.Queue()}
        first, second = MagicMock(spec=Connection), MagicMock(spec=Connection)
        links["a"].put_nowait(first)
        links["b"].put_nowait(second)

        async def reconnect_a() -> None:
            links["a"].put_nowait(MagicMock(spec=Connection))

        async def reconnect_b() -> None:
            self.assertTrue(links["a"].empty())
            links["b"].put_nowait(MagicMock(spec=Connection))

        with (patch.object(first, "disconnect", side_effect=reconnect_a) as drop_a,
              patch.object(second, "disconnect", side_effect=reconnect_b) as drop_b,
              patch("asyncio.sleep", new_callable=AsyncMock) as wait):
            await asyncio.wait_for(suite.interrupt(links), 1)
        drop_a.assert_awaited_once()
        drop_b.assert_awaited_once()
        self.assertTrue(links["b"].empty())
        self.assertEqual([call(6), call(6)], wait.await_args_list)

    async def test_suite_starts_all_requested_sensors_before_testing_and_cancels_them(self) -> None:
        running: set[str] = set()

        async def advertise(profile: sensor.Peripheral, duration: int, ready: asyncio.Event,
                            connected: asyncio.Queue[Connection] | None) -> None:
            self.assertEqual(180, duration)
            self.assertEqual(profile.name != "XP Test Band", connected is not None)
            running.add(profile.name)
            ready.set()
            try:
                await asyncio.Event().wait()
            finally:
                running.remove(profile.name)

        def run(target: list[str], name: str, coverage: bool, supplement: str, profile: str) -> None:
            self.assertEqual(["emulator"], target)
            self.assertEqual("BluetoothFlowTest", name)
            self.assertTrue(coverage)
            self.assertEqual(f"ble-{profile}", supplement)
            self.assertEqual({sensor.PROFILES[key].name for key in suite.CASES[profile]}, running)

        with (patch.object(suite, "advertise", advertise), patch.object(suite, "interrupt") as interrupt,
              patch.object(suite, "run_tests", run)):
            await suite.check(["emulator"], "band", True)
            self.assertFalse(running)
            interrupt.assert_not_awaited()
            await suite.check(["emulator"], "reconnect", True)
            interrupt.assert_awaited_once()
            self.assertFalse(running)

    async def test_cli_sensor_duration_and_suite_profiles(self) -> None:
        with patch.object(sys, "argv", ["ble_sensor.py", "strap", "--seconds", "25"]), patch.object(sensor, "advertise") as ad:
            await sensor.main()
            ad.assert_awaited_once()
            self.assertEqual((sensor.PROFILES["strap"], 25), ad.await_args_list[0].args[:2])
        args = ["ble_test.py", "--serial", "emulator-5576"]
        with (patch.object(suite, "emulator", return_value=["target"]) as choose, patch.object(suite, "check") as check,
              patch.object(suite, "install") as install, patch.object(sys, "argv", args)):
            await suite.main()
            choose.assert_called_once_with("emulator-5576", only=True)
            install.assert_called_once_with(["target"])
            self.assertEqual([call(["target"], name, False) for name in suite.CASES], check.await_args_list)
            check.reset_mock()
            with patch.object(sys, "argv", [*args, "--profile", "pair", "--coverage"]):
                await suite.main()
            check.assert_awaited_once_with(["target"], "pair", True)


class HelpTest(TestCase):
    def test_both_scripts_provide_help_without_opening_a_transport(self) -> None:
        for path in (suite.__file__, sensor.__file__):
            with (patch.object(sys, "argv", [path, "--help"]), redirect_stdout(io.StringIO()) as output,
                  self.assertRaises(SystemExit) as help_result):
                runpy.run_path(path, run_name="__main__")
            self.assertEqual(0, help_result.exception.code)
            self.assertIn("oximeter", output.getvalue())
