# ble-presence-android

個人の PC で「本人のスマホが近くにあるか」を BLE の電波の強さ (RSSI) で確かめる試作。ペアリングしただけの Android は Windows から RSSI が取れないため、スマホのアプリに BLE の広告を出させ、PC はそれを受けて RSSI を見る。Refs [ippoan/alc-app#1228](https://github.com/ippoan/alc-app/issues/1228)

## 広告の中身

- manufacturer data、company id `0xFFFF` (試験用)
- 中身は `"ALCP"` (ASCII 4 バイト) + 端末 ID 8 バイト。端末 ID は初回起動時に乱数で作り、以後は変わらない (画面に 16 桁の 16 進で出る)
- 接続不可・名前なし・TX power なし。`ADVERTISE_MODE_LOW_LATENCY` / `ADVERTISE_TX_POWER_HIGH`
- 常駐サービス (foreground service, `connectedDevice`) から出すので、画面を消しても続く

## APK の入れ方

Android 12 (API 31) 以上。

1. Actions の最新の `Build` run から artifact `app-debug` をダウンロードして展開する
   (`gh run download <run id> -R ippoan/ble-presence-android -n app-debug`)
2. USB デバッグを有効にしたスマホを繋いで `adb install -r app-debug.apk`
   (またはスマホに APK を送って開き、提供元不明のアプリを許可して入れる)
3. アプリ「BLE 近接の試作」を開いて「開始」。Bluetooth (付近のデバイス) と通知の権限を許可する
4. 通知に「近接の試作: 電波を出しています」が出れば広告中。「停止」で止まる

adb から試すとき:

```sh
adb shell pm grant org.ippoan.blepresence android.permission.BLUETOOTH_ADVERTISE
adb shell pm grant org.ippoan.blepresence android.permission.POST_NOTIFICATIONS
adb shell am start -n org.ippoan.blepresence/.MainActivity --ez autostart true
```

## 受信: tools/scan.py

[bleak](https://github.com/hbldh/bleak) で広告を受け、1 受信 = 1 行で CSV に書く。終了時に受信数・RSSI (平均/最小/最大/中央値)・受信間隔 (中央値/最大) を出す。

| 引数 | 意味 |
|---|---|
| `--id <16桁>` | 拾う端末 ID。省略時は `ALCP` で始まる全部 |
| `--seconds N` | 受ける秒数 (既定 60) |
| `--label <文字列>` | CSV の label 列 (距離・場所など) |
| `--out <csv>` | 追記先。CSV の列は `time,label,address,device_id,rssi` (time は JST の ISO 8601) |

### Linux

```sh
python3 -m venv .venv
.venv/bin/pip install -r tools/requirements.txt
.venv/bin/python tools/scan.py --seconds 60 --label 1m --out rssi.csv
```

BlueZ が要る。`bluetoothctl show` で `Powered: yes` を確認する。

### Windows

```powershell
py -m venv .venv
.venv\Scripts\pip install -r tools\requirements.txt
.venv\Scripts\python tools\scan.py --seconds 60 --label 1m --out rssi.csv
```

設定 → Bluetooth を オン にしておく。ペアリングは要らない。
