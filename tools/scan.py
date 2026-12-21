#!/usr/bin/env python3
"""ble-presence の広告を受けて RSSI を CSV に残す。Linux / Windows 共通。

拾うのは company id 0xFFFF の manufacturer data が b"ALCP" で始まるものだけ。
残りの 8 バイトが端末 ID (16 桁の 16 進で表示)。

例:
    python tools/scan.py --seconds 60 --label desk --out desk.csv
    python tools/scan.py --id 0123456789abcdef --seconds 30
"""
from __future__ import annotations

import argparse
import asyncio
import csv
import statistics
import sys
from datetime import datetime, timedelta, timezone

from bleak import BleakScanner

COMPANY_ID = 0xFFFF
MAGIC = b"ALCP"
JST = timezone(timedelta(hours=9))


def parse_args() -> argparse.Namespace:
    p = argparse.ArgumentParser(description="ble-presence の広告の RSSI を記録する")
    p.add_argument("--id", help="拾う端末 ID (16 桁の 16 進)。省略時は ALCP で始まる全部")
    p.add_argument("--seconds", type=float, default=60, help="受ける秒数 (既定 60)")
    p.add_argument("--label", default="", help="CSV の label 列に入れる文字列 (場所・距離など)")
    p.add_argument("--out", help="追記する CSV のパス。無ければ見出し行を書く")
    a = p.parse_args()
    if a.id is not None:
        a.id = a.id.lower()
        if len(a.id) != 16 or any(c not in "0123456789abcdef" for c in a.id):
            p.error("--id は 16 桁の 16 進で指定する")
    return a


async def scan(args: argparse.Namespace) -> list[tuple[datetime, str, str, int]]:
    rows: list[tuple[datetime, str, str, int]] = []

    def on_adv(device, adv) -> None:
        data = adv.manufacturer_data.get(COMPANY_ID)
        if not data or not data.startswith(MAGIC) or len(data) < len(MAGIC) + 8:
            return
        device_id = data[len(MAGIC):len(MAGIC) + 8].hex()
        if args.id and device_id != args.id:
            return
        now = datetime.now(JST)
        rows.append((now, device.address, device_id, adv.rssi))
        print(f"{now.isoformat(timespec='milliseconds')} {device.address} {device_id} {adv.rssi}", flush=True)

    kwargs = {"detection_callback": on_adv, "scanning_mode": "active"}
    if sys.platform.startswith("linux"):
        # BlueZ は同じ広告の重複を既定で捨てる。受信間隔を測るため重複も受ける。
        kwargs["bluez"] = {"filters": {"DuplicateData": True}}
    async with BleakScanner(**kwargs):
        await asyncio.sleep(args.seconds)
    return rows


def write_csv(path: str, label: str, rows) -> None:
    import os

    new = not os.path.exists(path) or os.path.getsize(path) == 0
    with open(path, "a", newline="", encoding="utf-8") as f:
        w = csv.writer(f)
        if new:
            w.writerow(["time", "label", "address", "device_id", "rssi"])
        for t, addr, did, rssi in rows:
            w.writerow([t.isoformat(timespec="milliseconds"), label, addr, did, rssi])


def summarize(rows, seconds: float) -> None:
    print("---- 要約 ----")
    print(f"受信数: {len(rows)} ({seconds:g} 秒)")
    if not rows:
        return
    rssi = [r[3] for r in rows]
    print(
        f"RSSI: 平均 {statistics.mean(rssi):.1f} / 最小 {min(rssi)} / 最大 {max(rssi)} / "
        f"中央値 {statistics.median(rssi):g} dBm"
    )
    ids = sorted({r[2] for r in rows})
    print(f"端末 ID: {', '.join(ids)}")
    times = [r[0] for r in rows]
    gaps = [(b - a).total_seconds() for a, b in zip(times, times[1:])]
    if gaps:
        print(f"受信間隔: 中央値 {statistics.median(gaps):.3f} 秒 / 最大 {max(gaps):.3f} 秒")
    else:
        print("受信間隔: (1 件のみ)")


def main() -> None:
    args = parse_args()
    rows = asyncio.run(scan(args))
    if args.out:
        write_csv(args.out, args.label, rows)
    summarize(rows, args.seconds)


if __name__ == "__main__":
    main()
