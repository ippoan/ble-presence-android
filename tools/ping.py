#!/usr/bin/env python3
"""ble-presence の呼びかけを出して、スマホの応答の RSSI を記録する (Linux / BlueZ)。

1. 呼びかけ: BlueZ の D-Bus (LEAdvertisingManager1) で
   company 0xFFFF の manufacturer data = b"ALCQ" + nonce 8 バイト を --timeout 秒だけ広告する
2. 同時に bleak で受け、b"ALCP" + 端末 ID 8 + HMAC-SHA256(鍵, nonce)[:8] の応答を拾う
   --key (32 桁の 16 進) を渡すと HMAC を検算して verified を付ける

例:
    python tools/ping.py --key <32桁> --label 1m --out rssi.csv
    python tools/ping.py --listen --timeout 60      # 呼びかけずに受けるだけ (応答が勝手に出ていないかの確認)
"""
import argparse
import asyncio
import csv
import hashlib
import hmac
import os
import secrets
import statistics
from datetime import datetime, timedelta, timezone

from bleak import BleakScanner
from dbus_fast import BusType, Variant
from dbus_fast.aio import MessageBus
from dbus_fast.service import PropertyAccess, ServiceInterface, dbus_property, method

COMPANY_ID = 0xFFFF
REQUEST_MAGIC = b"ALCQ"
RESPONSE_MAGIC = b"ALCP"
JST = timezone(timedelta(hours=9))
ADV_PATH = "/org/ippoan/blepresence/advertisement0"


class Advertisement(ServiceInterface):
    """org.bluez.LEAdvertisement1。接続不可の broadcast で manufacturer data だけを出す。"""

    def __init__(self, payload: bytes):
        super().__init__("org.bluez.LEAdvertisement1")
        self._payload = payload

    @method()
    def Release(self):
        pass

    @dbus_property(access=PropertyAccess.READ)
    def Type(self) -> "s":
        return "broadcast"

    @dbus_property(access=PropertyAccess.READ)
    def ManufacturerData(self) -> "a{qv}":
        return {COMPANY_ID: Variant("ay", self._payload)}


def parse_args() -> argparse.Namespace:
    p = argparse.ArgumentParser(description="ble-presence の呼びかけと応答の RSSI 記録")
    p.add_argument("--key", help="端末の鍵 (32 桁の 16 進)。渡すと HMAC を検算する")
    p.add_argument("--label", default="", help="CSV の label 列 (距離・場所など)")
    p.add_argument("--timeout", type=float, default=10, help="呼びかけ・受信の秒数 (既定 10)")
    p.add_argument("--out", help="追記する CSV のパス。無ければ見出し行を書く")
    p.add_argument("--adapter", default="hci0", help="BlueZ のアダプタ (既定 hci0)")
    p.add_argument("--listen", action="store_true", help="呼びかけずに受けるだけ")
    a = p.parse_args()
    if a.key is not None:
        try:
            a.key = bytes.fromhex(a.key)
        except ValueError:
            p.error("--key は 32 桁の 16 進で指定する")
        if len(a.key) != 16:
            p.error("--key は 32 桁の 16 進で指定する")
    return a


async def run(args: argparse.Namespace, nonce: bytes):
    rows = []  # (time, address, device_id, rssi, verified)
    expected = hmac.new(args.key, nonce, hashlib.sha256).digest()[:8] if args.key else None

    def on_adv(device, adv) -> None:
        data = adv.manufacturer_data.get(COMPANY_ID)
        if not data or not data.startswith(RESPONSE_MAGIC) or len(data) < 20:
            return
        device_id = data[4:12].hex()
        tag = data[12:20]
        if expected is None:
            verified = ""
        else:
            verified = "yes" if hmac.compare_digest(tag, expected) else "no"
        now = datetime.now(JST)
        rows.append((now, device.address, device_id, adv.rssi, verified))
        print(f"{now.isoformat(timespec='milliseconds')} {device.address} {device_id} {adv.rssi} {verified}", flush=True)

    scanner = BleakScanner(
        detection_callback=on_adv,
        scanning_mode="active",
        # BlueZ は同じ広告の重複を既定で捨てる。受信数を数えるため重複も受ける
        bluez={"filters": {"DuplicateData": True}},
    )

    bus = manager = None
    await scanner.start()
    try:
        if not args.listen:
            bus = await MessageBus(bus_type=BusType.SYSTEM).connect()
            bus.export(ADV_PATH, Advertisement(REQUEST_MAGIC + nonce))
            path = f"/org/bluez/{args.adapter}"
            obj = bus.get_proxy_object("org.bluez", path, await bus.introspect("org.bluez", path))
            manager = obj.get_interface("org.bluez.LEAdvertisingManager1")
            await manager.call_register_advertisement(ADV_PATH, {})
        started = datetime.now(JST)
        await asyncio.sleep(args.timeout)
    finally:
        if manager is not None:
            try:
                await manager.call_unregister_advertisement(ADV_PATH)
            except Exception as e:  # 止め損ねても BlueZ はプロセス終了で外す
                print(f"unregister: {e}")
        if bus is not None:
            bus.disconnect()
        await scanner.stop()
    return started, rows


def write_csv(path: str, label: str, nonce_hex: str, rows) -> None:
    new = not os.path.exists(path) or os.path.getsize(path) == 0
    with open(path, "a", newline="", encoding="utf-8") as f:
        w = csv.writer(f)
        if new:
            w.writerow(["time", "label", "nonce", "address", "device_id", "rssi", "verified"])
        for t, addr, did, rssi, ver in rows:
            w.writerow([t.isoformat(timespec="milliseconds"), label, nonce_hex, addr, did, rssi, ver])


def summarize(started, rows, args, nonce_hex: str) -> None:
    print("---- 要約 ----")
    print(f"nonce: {nonce_hex}" + (" (呼びかけなし)" if args.listen else ""))
    print(f"応答の受信数: {len(rows)} ({args.timeout:g} 秒)")
    if not rows:
        return
    if not args.listen:
        # 鍵があれば検算の通ったものだけを数える (前の nonce への応答の残りを除くため)
        first = next((r for r in rows if r[4] == "yes"), None) if args.key else rows[0]
        if first is None:
            print("最初の応答まで: (検算の通った応答なし)")
        else:
            print(f"最初の応答まで: {(first[0] - started).total_seconds():.2f} 秒")
    rssi = [r[3] for r in rows]
    print(
        f"RSSI: 平均 {statistics.mean(rssi):.1f} / 最小 {min(rssi)} / 最大 {max(rssi)} / "
        f"中央値 {statistics.median(rssi):g} dBm"
    )
    print(f"端末 ID: {', '.join(sorted({r[2] for r in rows}))}")
    if args.key:
        ok = sum(1 for r in rows if r[4] == "yes")
        print(f"verified: {ok}/{len(rows)}")


def main() -> None:
    args = parse_args()
    nonce = secrets.token_bytes(8)
    started, rows = asyncio.run(run(args, nonce))
    if args.out:
        write_csv(args.out, args.label, nonce.hex(), rows)
    summarize(started, rows, args, nonce.hex())


if __name__ == "__main__":
    main()
