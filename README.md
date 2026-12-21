# ble-presence-android

個人の PC で「本人のスマホが近くにあるか」を BLE の電波の強さ (RSSI) で確かめる試作。ペアリングしただけの Android は Windows から RSSI が取れないため、PC が BLE で呼びかけ、スマホのアプリが短く応答し、PC はその応答の RSSI を見る。電波を出し続けないので電池を食わず、応答は端末の鍵で署名するので偽装にも強い。Refs [ippoan/alc-app#1228](https://github.com/ippoan/alc-app/issues/1228)

## 呼びかけと応答

どちらも manufacturer data、company id `0xFFFF` (試験用)。

| 向き | 中身 | 長さ |
|---|---|---|
| 呼びかけ (PC → スマホ) | `"ALCQ"` + nonce 8 バイト (毎回乱数) | 12 |
| 応答 (スマホ → PC) | `"ALCP"` + 端末 ID 8 バイト + HMAC-SHA256(端末の鍵, nonce) の先頭 8 バイト | 20 |

- スマホは `BluetoothLeScanner.startScan(filters, settings, PendingIntent)` で待ち受ける。先頭 4 バイトが `ALCQ` のものだけを OS が拾い、`RequestReceiver` を起こす (常駐サービスは無い)。`SCAN_MODE_LOW_POWER`
- 応答は 8 秒だけ広告して止める。同じ nonce には 1 回だけ。応答中に別の nonce が来たら新しい方に替える
- 端末 ID (8 バイト) と鍵 (16 バイト) は初回起動時に乱数で作り、以後は変わらない。どちらも画面に 16 進で出る (試作なので鍵も表示する)
- 再起動すると待ち受けは外れる。アプリを開いて「待ち受け開始」を押し直す

## APK の入れ方

Android 12 (API 31) 以上。

1. Actions の最新の `Build` run から artifact `app-debug` をダウンロードして展開する
   (`gh run download <run id> -R ippoan/ble-presence-android -n app-debug`)
2. USB デバッグを有効にしたスマホを繋いで `adb install -r app-debug.apk`
   (またはスマホに APK を送って開き、提供元不明のアプリを許可して入れる)
3. アプリ「BLE 近接の試作」を開いて「待ち受け開始」。付近のデバイスの権限を許可する
4. 状態が「待ち受け中」になれば準備完了。「待ち受け停止」で止まる

adb から試すとき:

```sh
adb shell pm grant org.ippoan.blepresence android.permission.BLUETOOTH_SCAN
adb shell pm grant org.ippoan.blepresence android.permission.BLUETOOTH_ADVERTISE
adb shell am start -n org.ippoan.blepresence/.MainActivity --ez autostart true
```

## PC 側: tools/ping.py (Linux)

BlueZ の D-Bus (`LEAdvertisingManager1`、ライブラリは `dbus-fast`) で呼びかけを出し、同時に [bleak](https://github.com/hbldh/bleak) で応答を受ける。1 受信 = 1 行で CSV に書き、終了時に要約 (最初の応答までの秒数・受信数・RSSI の平均/最小/最大/中央値・verified) を出す。Windows 版は未作成。

| 引数 | 意味 |
|---|---|
| `--key <32桁>` | 端末の鍵 (画面に出る)。渡すと HMAC を検算して verified を出す |
| `--label <文字列>` | CSV の label 列 (距離・場所など) |
| `--timeout N` | 呼びかけ・受信の秒数 (既定 10) |
| `--out <csv>` | 追記先。列は `time,label,nonce,address,device_id,rssi,verified` (time は JST の ISO 8601) |
| `--listen` | 呼びかけずに受けるだけ (応答が勝手に出ていないかの確認用) |

```sh
python3 -m venv .venv
.venv/bin/pip install -r tools/requirements.txt
.venv/bin/python tools/ping.py --key <画面の鍵> --label 1m --out rssi.csv
```

BlueZ が要る。`bluetoothctl show` で `Powered: yes` を確認する。D-Bus の広告登録は通常ユーザーで通る (BlueZ の既定の D-Bus ポリシー)。
