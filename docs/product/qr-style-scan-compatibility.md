# QR style: scanner compatibility and performance

December 2026. This is the evidence behind the rounded QR style in
[DESIGN.md → QR codes](DESIGN.md#qr-codes). Rerun these checks before changing
the module geometry in `QRCodeStyle.swift` (iOS) or `QrSymbolStyle.kt` (Android).

## Summary

- The shipped style uses rounded-square modules and rounded finder markers. Its
  alignment markers stay standard squares. It scans as well as the old plain
  squares:
  - iOS: 114 → **116** of 144 decodes.
  - Android: 124 → **122** of 144 decodes. ML Kit, ZXing and ZBar each lose
    one try, all on the dense invoice in camera-like images, and ZXing-js
    gains one.
- On clean images, total decodes are the same or better on both platforms.
  The only clean-image loss for a single engine is one ML Kit decode on iOS
  (8 → 7). Apple Vision, the iPhone camera's engine, reads every clean image
  on both platforms. Over all 16 tries it gains a decode on iOS (14 → 15) and
  stays at 16 of 16 on Android.
- On a Pixel 6, three Google engines gave identical answers on all 192 test
  images: ML Kit bundled (what our app uses), ML Kit through Play services, and
  Play services Vision. The last is, as far as we know, what Chrome for Android's
  built-in barcode detector uses.
- **OpenCV's built-in detector cannot find rounded finder markers** (0 of 16).
  Every other engine ignores the marker shape. We accepted this.
- Two rules keep styled codes compatible:
  - **Never restyle the alignment marker.** With dotted alignment markers, jsQR
    read 0 of 4 Lightning address codes, even at full size. Standard ones fixed
    it (4 of 4).
  - **Keep module centres dark.** Every engine samples the centre of each module.
- Error correction is unchanged: iOS uses M, Android ZXing's default L. Moving
  Android to M for parity cost 7 of 72 decodes on the dense invoice, because
  denser codes get smaller modules. So it stays at L.
- Drawing cost:
  - Building a symbol costs about the same as before.
  - Drawing the vector path costs 1 to 9 ms more per frame, well inside the
    100 ms between animated frames.

## What ships

All geometry is in module units. Each platform has one even-odd path.

| Part | Geometry |
|---|---|
| Data module | Rounded square, inset 0.07 (side 0.86), corner radius 0.29 |
| Finder marker | 7×7 square radius 2.2, minus 5×5 radius 1.3, plus 3×3 radius 0.9 |
| Alignment marker | Standard 5×5 / 3×3 / 1×1 squares, sharp corners |
| Quiet zone | 1 module, inside the white card's 16 pt/dp padding |
| Colours | Black on white, never inverted |

## Method

- **Payloads:**
  - A Lightning address, `lightning:satoshi@minibits.cash` (version 3).
  - A synthetic 309-character BOLT11-style invoice (version 13 at M).
- **Conditions (8 per code):**
  - Clean: full size (480 px), 300 px, 200 px, and 300 px with a Gaussian blur.
  - Camera-like, on a grey 640 px scene:
    - Perspective tilt with blur.
    - 45 % contrast with noise.
    - Small in frame, rotated 8°, JPEG quality 55.
    - Rotated 20° with a glare hot spot.
- **Scanners:**
  - Apple Vision `VNDetectBarcodesRequest` on macOS 26.7.
  - Google ML Kit `barcode-scanning` 17.3.0 on an Android 17 emulator. The
    bundled engine, ML Kit through Play services 18.3.1 and Play services
    Vision 20.1.3 were checked on a physical Pixel 6.
  - Chrome 159's `BarcodeDetector` on macOS.
  - ZXing core 3.5.3 on Android.
  - zxing-cpp 3.2.2.
  - ZBar 0.23.95.
  - WeChat QR (OpenCV contrib 4.14).
  - ZXing-js 0.23.0.
  - jsQR 1.4.0.
  - OpenCV 4.14 `QRCodeDetector` and `QRCodeDetectorAruco`.
- **Scoring:**
  - A decode counts only if the text matches the payload exactly.
  - "All" adds up the nine scanners other than OpenCV, which is shown but not
    counted.
  - Each style gets 16 tries per scanner: 2 payloads × 8 conditions.
- **Browsers:**
  - Safari, every iOS browser and Firefox have no built-in detector, so web
    wallets bundle a JavaScript scanner, usually ZXing-js or jsQR. Those are
    scored.
  - Chrome on macOS matched Apple Vision decode for decode, consistent with it
    using the system detector.
- **Not covered:**
  - Google Lens and the Pixel camera app, which can't be fed test images.
  - Real photos of a phone screen.
  - Hardware point-of-sale scanners.

## Results: the shipped renders

These scores come from the apps' own drawing code: SwiftUI `ImageRenderer` at
3× on iOS, and the Compose screenshot renderer on Android. "Before" is each
app's previous square output.

| Render | All (of 144) | Camera-like (of 72) | Invoice (of 72) | Address (of 72) | Apple Vision | Google ML Kit | Chrome (Mac) | ZXing (Java) | zxing-cpp | ZBar | WeChat | ZXing-js | jsQR | OpenCV* |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| iOS, before (CoreImage squares, EC M) | 114 | 46 | 48 | 66 | 14 | 12 | 14 | 12 | 16 | 12 | 16 | 8 | 10 | 13 |
| iOS, after (rounded, EC M) | 116 | 48 | 49 | 67 | 15 | 13 | 15 | 12 | 14 | 12 | 16 | 9 | 10 | 0 |
| Android, before (ZXing squares, EC L) | 124 | 53 | 58 | 66 | 16 | 14 | 16 | 14 | 16 | 13 | 16 | 9 | 10 | 13 |
| Android, after (rounded, EC L) | 122 | 50 | 56 | 66 | 16 | 13 | 16 | 13 | 16 | 12 | 16 | 10 | 10 | 0 |

By condition (decodes out of 18 = 9 scanners × 2 payloads):

| Render | Full size | 300 px | 200 px | 300 px blurred | Tilted | Low contrast + noise | Small + JPEG | Rotated + glare |
|---|---|---|---|---|---|---|---|---|
| iOS, before (CoreImage squares, EC M) | 18 | 18 | 15 | 17 | 11 | 9 | 11 | 15 |
| iOS, after (rounded, EC M) | 18 | 18 | 15 | 17 | 12 | 11 | 10 | 15 |
| Android, before (ZXing squares, EC L) | 17 | 18 | 18 | 18 | 14 | 11 | 14 | 14 |
| Android, after (rounded, EC L) | 18 | 18 | 18 | 18 | 13 | 10 | 13 | 14 |

## Results: style exploration

These codes were generated from the same payloads with a reference encoder at
EC M and drawn in twelve variants. Every styled variant except liquid keeps a
standard alignment marker.

| Module style | Finder markers | All (of 144) | Camera-like (of 72) | Apple Vision | Google ML Kit | Chrome (Mac) | ZXing (Java) | zxing-cpp | ZBar | WeChat | ZXing-js | jsQR | OpenCV* |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| Plain squares (today's look) | square | 111 | 45 | 14 | 12 | 14 | 11 | 15 | 12 | 16 | 8 | 9 | 12 |
| Plain squares | rounded | 110 | 45 | 14 | 13 | 14 | 10 | 15 | 12 | 16 | 7 | 9 | 0 |
| Rounded squares | square | 117 | 49 | 15 | 13 | 15 | 12 | 16 | 13 | 15 | 9 | 9 | 13 |
| **Rounded squares (shipped)** | rounded | 115 | 47 | 15 | 13 | 15 | 12 | 15 | 12 | 15 | 9 | 9 | 0 |
| Dots | square | 116 | 47 | 15 | 13 | 15 | 12 | 15 | 12 | 16 | 9 | 9 | 12 |
| Dots | rounded | 116 | 47 | 15 | 14 | 15 | 12 | 14 | 12 | 16 | 9 | 9 | 0 |
| Liquid | square | 109 | 43 | 14 | 12 | 14 | 10 | 15 | 12 | 15 | 8 | 9 | 12 |
| Liquid | rounded | 108 | 44 | 13 | 12 | 13 | 11 | 15 | 12 | 15 | 8 | 9 | 0 |
| Vertical pills | square | 113 | 45 | 15 | 11 | 15 | 12 | 15 | 12 | 15 | 9 | 9 | 10 |
| Vertical pills | rounded | 114 | 45 | 15 | 13 | 15 | 12 | 14 | 12 | 15 | 9 | 9 | 0 |
| Dots + centre glyph | square | 105 | 40 | 14 | 9 | 14 | 11 | 14 | 11 | 14 | 9 | 9 | 10 |
| Dots + centre glyph | rounded | 103 | 38 | 13 | 10 | 13 | 11 | 13 | 11 | 13 | 9 | 10 | 0 |

\* OpenCV is shown but not counted.

Takeaways:
- Rounded squares and dots score highest.
- Liquid and the centre glyph score below plain squares in camera-like
  conditions.
- The glyph forces error correction H, which makes codes denser, and it is the
  worst variant for ML Kit.

## Performance

**iOS** (shipped `QRCodeStyle.swift` compiled with `-O`, Apple silicon Mac).
"Build" encodes the payload and creates the symbol. "Render" is SwiftUI's
`ImageRenderer` for a 248 pt code at 3×, forced to produce pixels. "CPU fill" is
a plain Core Graphics fill of the same path at 744 px, an upper bound.

| Payload | QR version | Build before (ms) | Build after (ms) | Render before (ms) | Render after (ms) | CPU fill after (ms) |
|---|---|---|---|---|---|---|
| Lightning address | 3 | 0.19 | 0.26 | 1.15 | 2.26 | 1.09 |
| Animated frame (size L) | 11 | 1.11 | 1.18 | 0.72 | 3.90 | 8.27 |
| Invoice | 13 | 1.31 | 1.67 | 1.58 | 4.87 | 14.47 |
| 1,500 characters | 32 | 6.52 | 7.58 | 0.83 | 9.60 | 63.97 |
| 2,300 characters (max) | 40 | 9.56 | 11.41 | 1.23 | 9.46 | 139.62 |

**Android** (app code in an instrumented test on an Android 17 arm64 emulator).
"Build" before is ZXing plus bitmap fill; after is ZXing plus `QrSymbol`. "Draw"
is a software canvas at 651 px (248 dp at 2.625×). After includes building the
path.

| Payload | QR version (L) | Build before (ms) | Build after (ms) | Draw before (ms) | Draw after (ms) |
|---|---|---|---|---|---|
| Lightning address | 2 | 0.43 | 0.43 | 1.27 | 0.73 |
| Animated frame (size L) | 9 | 2.56 | 2.49 | 1.29 | 2.52 |
| Invoice | 11 | 2.43 | 2.74 | 1.37 | 2.91 |
| 1,500 characters | 28 | 10.34 | 16.41 | 1.37 | 10.14 |
| 2,300 characters | 36 | 14.98 | 28.26 | 1.25 | 20.17 |

Animated ecash frames are versions 5 to 11 and change every 100 to 500 ms. Each
frame costs a few milliseconds on both platforms. Very large static codes cost
more, but they are drawn once and then cached.

## Automated checks

- iOS `QRCodeStyleTests` and Android `QrSymbolStyleTest` mirror each other.
  They cover:
  - The module grid read back without its quiet zone.
  - Alignment positions verified against real symbols across QR versions.
  - Markers drawn separately from data modules.
  - Styled symbols rasterized and decoded back to their payload, from a short
    address up to a 1,500-character payload. iOS decodes with CoreImage's
    detector, Android with ZXing.
- The ISO 18004 alignment table in `QRCodeStyle.swift` was also checked against
  all 40 versions. Android uses ZXing's own table.
