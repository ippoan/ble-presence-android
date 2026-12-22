#!/usr/bin/env python3
"""方法 A: PC が「つながれる側」になり、携帯が自分からつなぎに来るまでの秒を測る (Linux / BlueZ、管理者権限なし)。

1 回ごとに 広告を始める → 携帯の接続と名乗り (GATT の書き込み) を待つ → 広告を止めて切る、を繰り返す。
    python tools/autoconnect.py --count 10 --label doze --out a.csv

- connect_s: 広告の登録が済んでから、BlueZ がその機器を「接続」にするまで。始める前から Classic で
  つながっていると変化が出ないので空になる
- hello_s: 同じ起点から、携帯の名乗りが届くまで。成功・失敗はこちらで決める
- この PC とのペアリングの登録や、検出可能の設定には触らない
"""
import argparse
import asyncio
import csv
import os
import random
import statistics
import time
from datetime import datetime, timedelta, timezone

from dbus_fast import BusType, Message, MessageType, Variant
from dbus_fast.aio import MessageBus
from dbus_fast.service import PropertyAccess, ServiceInterface, dbus_property, method

SERVICE = "7a1c0001-5b0e-4c57-9d35-0a6f1228c815"
HELLO = "7a1c0002-5b0e-4c57-9d35-0a6f1228c815"
APP_PATH = "/org/ippoan/autoconnect"
SERVICE_PATH = APP_PATH + "/service0"
CHAR_PATH = SERVICE_PATH + "/char0"
ADV_PATH = "/org/ippoan/autoconnect_adv"
DEVICE = "org.bluez.Device1"
JST = timezone(timedelta(hours=9))
HEADER = ["time", "label", "trial", "result", "connect_s", "hello_s", "phone_ms", "screen", "idle",
          "keep", "charging", "seq", "device_id", "interval_ms"]


class Advertisement(ServiceInterface):
    def __init__(self, interval_ms):
        super().__init__("org.bluez.LEAdvertisement1")
        self._interval = interval_ms

    @method()
    def Release(self):
        pass

    @dbus_property(access=PropertyAccess.READ)
    def Type(self) -> "s":
        return "peripheral"

    @dbus_property(access=PropertyAccess.READ)
    def ServiceUUIDs(self) -> "as":
        return [SERVICE]

    # 書かないと Linux の既定 (1.28 秒) になり、携帯が見つけるまでが延びる
    @dbus_property(access=PropertyAccess.READ)
    def MinInterval(self) -> "u":
        return self._interval

    @dbus_property(access=PropertyAccess.READ)
    def MaxInterval(self) -> "u":
        return self._interval


class GattService(ServiceInterface):
    def __init__(self):
        super().__init__("org.bluez.GattService1")

    @dbus_property(access=PropertyAccess.READ)
    def UUID(self) -> "s":
        return SERVICE

    @dbus_property(access=PropertyAccess.READ)
    def Primary(self) -> "b":
        return True


class HelloCharacteristic(ServiceInterface):
    def __init__(self, on_hello):
        super().__init__("org.bluez.GattCharacteristic1")
        self._on_hello = on_hello

    @dbus_property(access=PropertyAccess.READ)
    def UUID(self) -> "s":
        return HELLO

    @dbus_property(access=PropertyAccess.READ)
    def Service(self) -> "o":
        return SERVICE_PATH

    @dbus_property(access=PropertyAccess.READ)
    def Flags(self) -> "as":
        return ["write"]

    @method()
    def WriteValue(self, value: "ay", options: "a{sv}"):
        device = options.get("device")
        self._on_hello(bytes(value), device.value if device else None)


def now():
    return datetime.now(JST).isoformat(timespec="milliseconds")


class Bench:
    def __init__(self, bus, adapter, interval_ms):
        self.bus = bus
        self.adapter = f"/org/bluez/{adapter}"
        self.adv = Advertisement(interval_ms)
        self.connected = {}  # 機器の path → 接続になった時刻
        self.hello = None  # (時刻, 中身, 機器の path)
        self.got = asyncio.Event()

    async def call(self, path, interface, member, signature="", body=()):
        r = await self.bus.call(Message(destination="org.bluez", path=path, interface=interface,
                                        member=member, signature=signature, body=list(body)))
        if r.message_type == MessageType.ERROR:
            raise RuntimeError(f"{member}: {r.error_name} {r.body}")
        return r.body

    def on_message(self, m):
        if m.message_type != MessageType.SIGNAL:
            return
        if m.member == "PropertiesChanged" and m.body[0] == DEVICE:
            path, props = m.path, m.body[1]
        elif m.member == "InterfacesAdded" and DEVICE in m.body[1]:
            path, props = m.body[0], m.body[1][DEVICE]
        else:
            return
        if "Connected" in props and props["Connected"].value:
            self.connected.setdefault(path, time.monotonic())

    def on_hello(self, value, device):
        if self.hello is None and len(value) == 14 and value[0] == 1:
            self.hello = (time.monotonic(), value, device)
            self.got.set()

    async def setup(self):
        self.bus.export(SERVICE_PATH, GattService())
        self.bus.export(CHAR_PATH, HelloCharacteristic(self.on_hello))
        self.bus.export(ADV_PATH, self.adv)
        self.bus.add_message_handler(self.on_message)
        for rule in ("type='signal',sender='org.bluez',interface='org.freedesktop.DBus.Properties',member='PropertiesChanged'",
                     "type='signal',sender='org.bluez',interface='org.freedesktop.DBus.ObjectManager',member='InterfacesAdded'"):
            await self.bus.call(Message(destination="org.freedesktop.DBus", path="/org/freedesktop/DBus",
                                        interface="org.freedesktop.DBus", member="AddMatch", signature="s", body=[rule]))
        await self.call(self.adapter, "org.bluez.GattManager1", "RegisterApplication", "oa{sv}", [APP_PATH, {}])

    async def advertise(self):
        await self.call(self.adapter, "org.bluez.LEAdvertisingManager1", "RegisterAdvertisement", "oa{sv}", [ADV_PATH, {}])

    async def stop_advertising(self):
        await self.call(self.adapter, "org.bluez.LEAdvertisingManager1", "UnregisterAdvertisement", "o", [ADV_PATH])

    async def trial(self, timeout):
        """(接続の秒 | None, 名乗りの秒 | None, 名乗りの中身 | None)"""
        self.connected.clear()
        self.hello = None
        self.got.clear()
        await self.advertise()
        t0 = time.monotonic()
        try:
            await asyncio.wait_for(self.got.wait(), timeout)
        except asyncio.TimeoutError:
            pass
        finally:
            await self.stop_advertising()  # 切る前に止める。先に切ると、すぐつなぎ直される
        hello, seen = self.hello, dict(self.connected)
        # 切るのは、この回に新しくつながった機器と名乗った機器だけ
        for path in set(seen) | ({hello[2]} if hello and hello[2] else set()):
            try:
                await self.call(path, DEVICE, "Disconnect")
            except RuntimeError as e:
                print(f"  切断できない: {e}")
        if hello:
            at = seen.get(hello[2])
            return (at - t0 if at else None), hello[0] - t0, hello[1]
        return (min(seen.values()) - t0 if seen else None), None, None


async def run(a):
    bus = await MessageBus(bus_type=BusType.SYSTEM).connect()
    b = Bench(bus, a.adapter, a.interval_ms)
    hellos, failed = [], 0
    try:
        await b.setup()
        for i in range(1, a.count + 1):
            if a.prompt:
                await asyncio.to_thread(input, f"[{i}/{a.count}] 携帯の用意ができたら Enter: ")
            at = now()
            conn, hello, value = await b.trial(a.timeout)
            conn_text = f"{conn:.2f}" if conn is not None else ""
            if value:
                hellos.append(hello)
                flags = value[1]
                screen, idle, keep, charging = ("on" if flags & 1 else "off"), bool(flags & 2), bool(flags & 4), bool(flags & 8)
                phone_ms, seq = int.from_bytes(value[2:4], "big"), int.from_bytes(value[4:6], "big")
                row = [at, a.label, i, "ok", conn_text, f"{hello:.2f}", phone_ms, screen, idle, keep, charging, seq,
                       value[6:14].hex(), a.interval_ms]
                print(f"[{i}/{a.count}] 接続 {conn_text or '-'} 秒 / 名乗り {hello:.2f} 秒 / 画面 {screen} Doze={idle} 常駐={keep} 充電中={charging} #{seq}", flush=True)
            else:
                failed += 1
                result = "connected_only" if conn is not None else "timeout"
                row = [at, a.label, i, result, conn_text] + [""] * 8 + [a.interval_ms]
                print(f"[{i}/{a.count}] 失敗 ({'つながったが名乗りが無い ' + conn_text + ' 秒' if conn is not None else 'つながらない'}、{a.timeout:g} 秒待った)", flush=True)
            if a.out:
                new = not os.path.exists(a.out) or os.path.getsize(a.out) == 0
                with open(a.out, "a", newline="", encoding="utf-8") as f:
                    w = csv.writer(f)
                    if new:
                        w.writerow(HEADER)
                    w.writerow(row)
            if i < a.count and not a.prompt:
                await asyncio.sleep(random.uniform(*a.gap))
    finally:
        bus.disconnect()  # 広告と GATT の登録は、BlueZ が接続の終わりで外す
        print("---- 要約 ----")
        if hellos:
            print(f"名乗りまで: 中央値 {statistics.median(hellos):.2f} / 最大 {max(hellos):.2f} 秒 (成功 {len(hellos)} 回だけの値)")
        print(f"成功 {len(hellos)} / 失敗 {failed}")


def main():
    p = argparse.ArgumentParser(description="方法 A の接続までの時間の記録")
    p.add_argument("--count", type=int, default=10)
    p.add_argument("--timeout", type=float, default=120, help="名乗りが無ければ失敗にする秒数")
    p.add_argument("--gap", type=float, nargs=2, default=(20, 40), metavar=("MIN", "MAX"), help="次までの間 (秒、乱数)")
    p.add_argument("--prompt", action="store_true", help="毎回 Enter を待つ (画面を消した直後の測定用)")
    p.add_argument("--interval-ms", type=int, default=100, help="広告の間隔")
    p.add_argument("--label", default="")
    p.add_argument("--out", help="追記する CSV")
    p.add_argument("--adapter", default="hci0")
    try:
        asyncio.run(run(p.parse_args()))
    except KeyboardInterrupt:
        pass


if __name__ == "__main__":
    main()
