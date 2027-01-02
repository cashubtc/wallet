# Running the Nearby device suite

`CONTRACT.md` says what is tested, `ISSUES.md` what is known to fail. This file
says how to run it. Everything here drives two real phones over USB; nothing
needs a simulator.

## Files

| File | What it does |
|---|---|
| `lab.py` | Reads the screens, taps, types, takes screenshots on both phones |
| `cases.py` | The cases. `python3 cases.py <case> <direction>`, direction `AI` (Android pays iPhone) or `IA` |
| `block.py` | Steps 2 to 4 below in one go for one direction, without the slow cases |
| `ios-driver/` | A small UI test target that keeps running on the iPhone and takes commands over USB. It is not part of the app |
| `results.jsonl` | One line per case that ran, written to `$NEARBY_OUT` |

## 1. Install the same commit on both phones

Install over the existing app. Never uninstall and never clear app data, the
wallets hold ecash.

```bash
cd android && ./gradlew :app:assembleDebug && adb install -r app/build/outputs/apk/debug/app-debug.apk
```

```bash
cd ios && xcodebuild -project CashuWallet.xcodeproj -scheme CashuWallet -configuration Debug -destination "id=$NEARBY_IOS_UDID" -allowProvisioningUpdates build
```

Then install the built app with `xcrun devicectl device install app --device "$NEARBY_IOS_UDID" <path to CashuWallet.app>`.

## 2. Start the iPhone driver

Needs `xcodegen`, and Developer Mode and UI Automation switched on in the
iPhone's settings.

```bash
cd ios-driver && NEARBY_IOS_TEAM=<team id> xcodegen
```

```bash
xcodebuild test -project NearbyDriver.xcodeproj -scheme NearbyDriver -destination "id=$NEARBY_IOS_UDID" -allowProvisioningUpdates
```

Leave it running. It is ready when the log says `NEARBY-DRIVER READY`.

## 3. Environment

| Variable | Value |
|---|---|
| `NEARBY_IOS_UDID` | Hardware id of the iPhone |
| `NEARBY_ADB_SERIAL` | Serial of the Android phone, if more than one is connected |
| `NEARBY_ADB` | Path to `adb`, if it is not on the `PATH` |
| `NEARBY_ANDROID_PKG` | Default `com.cashu.me.debug` |
| `NEARBY_OUT` | Existing folder for screenshots and `results.jsonl` |
| `NEARBY_RESET` | Set to 1 to switch the iPhone's Bluetooth off and on before a case. Got past NB-01 before it was fixed; leave it unset |

Both wallets need test sats at `https://mutiny.cashudevkit.org`; 5,000 on each
phone is enough for one run. The runner refuses to pay from any mint that is not
a test mint.

The iPhone's mint sheet cannot be read by the runner (NB-05), so `lab.py` picks
the mint by its position. Set `IOS_MINT_ROWS` to the rows on your iPhone first.

## 4. Order of a full run

Every step runs in both directions, once with `AI` and once with `IA`.

1. `p14`, ten times. If this fails, every other case will need retries; the
   retries are written into the results.
2. A receiver that is not remembered: `v2345`, `v5`, `v6`, then a full check
   with `p1` (V1 and P1).
3. Now remembered: `p1` again (V7), `d2`, `p1 <dir> 1023 P4`, `p6`, `p7`, `p8`, `p12`, `p13`.
4. With the request listed on the payer: `d3`, `d4 <dir> "New Name"`, `d7`, `d5`, `d6`, `d8`.
5. By hand: S1 to S4, P9 to P11, V8, V9, E2 to E4, as the contract describes.

## 5. Android's side of a failed connection

```bash
adb logcat -v time | grep -E "BitchatBleTransport|BluetoothGatt"
```

`MTU timeout`, followed by `setup watchdog timeout`, is NB-01.
