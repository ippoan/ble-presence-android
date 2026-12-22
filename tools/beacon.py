#!/usr/bin/env python3
"""方法 C: 携帯が出し続ける広告 ("ALCB") を受けて記録する (Linux / BlueZ、管理者権限なし)。

    python tools/beacon.py trials --count 10 --label screen-off --out c.csv
        受信の開始 → 最初の 1 件までの秒を --count 回測る。最初の 1 件の後も --hold 秒受け、間隔と強さを記録する
    python tools/beacon.py watch --hours 8 --out watch.csv
        受け続けて 1 分ごとの受信数・最長の途切れ・強さを記録する (出続けているか・いつ止まったか)

携帯が 2 台以上あるときは --id <端末 ID 16 桁> で 1 台に絞る。Ctrl+C で止めても、そこまでの要約が出る。
"""
import argparse
import asyncio
import csv
import os
import random
import statistics
import time
from datetime import datetime, timedelta, timezone

from bleak import BleakScanner

COMPANY_ID = 0xFFFF
MAGIC = b"ALCB"
JST = timezone(timedelta(hours=9))


def parse(data):
    """(端末 ID, 間隔, 常駐, 開始の番号)。違う広告なら None。"""
    if not data or len(data) != 16 or not data.startswith(MAGIC):
        return None
    return data[4:12].hex(), "balanced" if data[12] else "low", bool(data[13]), int.from_bytes(data[14:16], "big")


class Receiver:
    """1 回の受信。rows = (monotonic, 端末 ID, 間隔, 常駐, 開始の番号, rssi)"""

    def __init__(self, want_id):
        self.want_id = want_id
        self.rows = []
        self.first = asyncio.Event()
        self.scanner = BleakScanner(
            detection_callback=self._on_adv,
            scanning_mode="active",
            # BlueZ は同じ広告の重複を既定で捨てる。間隔を測るため重複も受ける
            bluez={"filters": {"DuplicateData": True}},
        )

    def _on_adv(self, _device, adv):
        got = parse(adv.manufacturer_data.get(COMPANY_ID))
        if got is None or (self.want_id and got[0] != self.want_id):
            return
        self.rows.append((time.monotonic(), *got, adv.rssi))
        self.first.set()


def now():
    return datetime.now(JST).isoformat(timespec="milliseconds")


def append(path, header, row):
    if not path:
        return
    new = not os.path.exists(path) or os.path.getsize(path) == 0
    with open(path, "a", newline="", encoding="utf-8") as f:
        w = csv.writer(f)
        if new:
            w.writerow(header)
        w.writerow(row)


async def trials(a):
    header = ["time", "label", "trial", "result", "first_s", "count", "gap_median_s", "gap_max_s",
              "rssi_median", "device_id", "mode", "keep", "run"]
    firsts, failed = [], 0
    try:
        for i in range(1, a.count + 1):
            if a.prompt:
                await asyncio.to_thread(input, f"[{i}/{a.count}] 携帯の用意ができたら Enter: ")
            r = Receiver(a.id)
            at, t0 = now(), time.monotonic()  # 端末が探し始めた時刻。受信の準備にかかる時間も含める
            await r.scanner.start()
            try:
                await asyncio.wait_for(r.first.wait(), a.timeout)
                await asyncio.sleep(a.hold)
            except asyncio.TimeoutError:
                pass
            finally:
                await r.scanner.stop()
            if r.rows:
                first = r.rows[0][0] - t0
                firsts.append(first)
                gaps = [y[0] - x[0] for x, y in zip(r.rows, r.rows[1:])]
                gm = f"{statistics.median(gaps):.3f}" if gaps else ""
                gx = f"{max(gaps):.3f}" if gaps else ""
                rssi = statistics.median(x[5] for x in r.rows)
                ids = sorted({x[1] for x in r.rows})
                last = r.rows[-1]
                append(a.out, header, [at, a.label, i, "ok", f"{first:.3f}", len(r.rows), gm, gx, rssi,
                                       "+".join(ids), last[2], last[3], last[4]])
                print(f"[{i}/{a.count}] 最初の 1 件 {first:.2f} 秒 / {len(r.rows)} 件 / 間隔 中央値 {gm or '-'} 最長 {gx or '-'} 秒"
                      f" / {rssi:g} dBm / {last[2]} 常駐={last[3]} #{last[4]}", flush=True)
                if len(ids) > 1:
                    print("  ⚠ 2 台以上を受けた。--id で 1 台に絞る:", ", ".join(ids))
            else:
                failed += 1
                append(a.out, header, [at, a.label, i, "timeout"] + [""] * 9)
                print(f"[{i}/{a.count}] 失敗: {a.timeout:g} 秒受けられなかった", flush=True)
            if i < a.count and not a.prompt:
                await asyncio.sleep(random.uniform(*a.gap))
    finally:
        print("---- 要約 ----")
        if firsts:
            print(f"最初の 1 件まで: 中央値 {statistics.median(firsts):.2f} / 最大 {max(firsts):.2f} 秒 (成功 {len(firsts)} 回だけの値)")
        print(f"成功 {len(firsts)} / 失敗 {failed}")


async def watch(a):
    header = ["time", "label", "count", "gap_max_s", "rssi_median", "run"]
    r = Receiver(a.id)
    start = last_rx = time.monotonic()
    total, longest, last_at = 0, 0.0, None
    await r.scanner.start()
    try:
        while time.monotonic() - start < a.hours * 3600:
            await asyncio.sleep(60)
            rows, r.rows = r.rows, []
            end = time.monotonic()
            gap = 0.0
            for x in rows:
                gap = max(gap, x[0] - last_rx)
                last_rx = x[0]
            gap = max(gap, end - last_rx)  # まだ続いている途切れも数える
            longest = max(longest, gap)
            total += len(rows)
            if rows:
                last_at = now()
            rssi = statistics.median(x[5] for x in rows) if rows else ""
            runs = "+".join(str(n) for n in sorted({x[4] for x in rows}))
            append(a.out, header, [now(), a.label, len(rows), f"{gap:.1f}", rssi, runs])
            print(f"{now()} {len(rows)} 件 / 最長の途切れ {gap:.1f} 秒 / {rssi} dBm / 開始の番号 {runs or '-'}", flush=True)
    finally:
        await r.scanner.stop()
        print("---- 要約 ----")
        print(f"{(time.monotonic() - start) / 3600:.2f} 時間 / {total} 件 / 最長の途切れ {longest:.1f} 秒 / 最後に受けた分 {last_at or '(無し)'}")


def main():
    p = argparse.ArgumentParser(description="方法 C の受信の記録")
    sub = p.add_subparsers(dest="cmd", required=True)
    t = sub.add_parser("trials")
    t.add_argument("--count", type=int, default=10)
    t.add_argument("--timeout", type=float, default=60, help="1 件も受けなければ失敗にする秒数")
    t.add_argument("--hold", type=float, default=15, help="最初の 1 件の後も受ける秒数")
    t.add_argument("--gap", type=float, nargs=2, default=(3, 8), metavar=("MIN", "MAX"), help="次までの間 (秒、乱数)")
    t.add_argument("--prompt", action="store_true", help="毎回 Enter を待つ")
    w = sub.add_parser("watch")
    w.add_argument("--hours", type=float, default=8)
    for s in (t, w):
        s.add_argument("--label", default="")
        s.add_argument("--out", help="追記する CSV")
        s.add_argument("--id", help="端末 ID (16 桁の 16 進)")
    a = p.parse_args()
    try:
        asyncio.run(trials(a) if a.cmd == "trials" else watch(a))
    except KeyboardInterrupt:
        pass


if __name__ == "__main__":
    main()
