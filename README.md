# Proximity attendance

A serverless classroom attendance system: the teacher's phone sends a Bluetooth call signal and an
ultrasound code, each student's phone answers with a short-lived Bluetooth beacon, and the teacher's
phone marks who is in the room. Full requirements, UML and pipelines are in the project's
requirements doc.

This repository is at **Phase 0: feasibility**. Before the real apps are built, the
**Phase 0 Lab** app tests the two riskiest assumptions on real phones:

1. Phones can play and hear the ultrasound code reliably in a real classroom, and it does not
   carry through walls.
2. One teacher phone can hear 150+ student beacons quickly.

## Get the app

Every push to `main` builds the app on GitHub Actions and attaches it to the
[**phase0-latest** release](../../releases/tag/phase0-latest) as `phase0-lab.apk`.
Open that page on each Android phone (Android 9 or later), download the APK and install it
(allow "install unknown apps" for the browser when asked).

## Running a test

1. Open the app on every phone and tap **Grant permissions**. Turn on Bluetooth and Location.
2. One phone: **Teacher mode** → **Start session**. Media volume at maximum.
3. Every other phone: **Student mode** → **Start**. Note each phone's tag and model.
4. Watch the teacher screen: phones seen, phones carrying a valid ultrasound code, and how long it took.
5. **Share results** on the teacher phone and **Share log** on a few students when done.

The step-by-step test plan, with pass criteria for each test, is in
[docs/phase0-test-plan.md](docs/phase0-test-plan.md).

## Repository layout

| Path | What it is |
| --- | --- |
| `core/` | Pure Kotlin library shared by every app: ultrasound modem, Bluetooth payload formats, code schedule. Unit-tested on the JVM. |
| `phase0-lab/` | Android test app with Teacher and Student modes. No third-party libraries. |
| `tools/sim/` | Python reference model of the modem and a stress test (noise, echo, clock drift, roll-off). The Kotlin code must match it. |
| `docs/` | Test plan. |
| `.github/workflows/build.yml` | CI: unit tests, APK build, reference-model test, publish the APK. |

## Building locally

Requirements: JDK 17 and Android Studio (Ladybug or later) or the Android SDK with platform 35.

```bash
./gradlew :core:test                 # unit tests
./gradlew :phase0-lab:assembleDebug  # APK in phase0-lab/build/outputs/apk/debug/
```

Reference model: `cd tools/sim && pip install numpy scipy && python test_modem.py`

## Ultrasound modem (Phase 0)

| Item | Value |
| --- | --- |
| Sample rate | 48 kHz (44.1 kHz fallback on the microphone) |
| Sync tone | 19.5 kHz, 150 ms |
| Data | 4-FSK at 18.0 / 18.375 / 18.75 / 19.125 kHz, 50 ms per symbol, 2 bits per symbol |
| Frame | sync + 20 symbols (32-bit code + CRC-8/ATM) + 100 ms gap = 1.25 s |
| Code rotation | new random code every 5 s on the teacher phone |
| Decoder | Goertzel filters on 10 ms blocks to find the end of the sync tone, then one filter bank per symbol with a 10 ms guard at each edge |

In simulation the decoder recovers every frame with 200 ppm clock drift, two echoes and high-frequency
roll-off, with no false frames from noise or speech-band interference.

## Bluetooth payloads (Phase 0)

Both payloads are one 128-bit service UUID in a legacy, non-connectable advertisement.

| Bytes | Teacher call (`a771…`) | Student beacon (`a772…`) |
| --- | --- | --- |
| 0–1 | magic `A7 71` | magic `A7 72` |
| 2 | version 1 | version 1 |
| 3 | flags | flags (bit 0 = heard ultrasound) |
| 4–7 | session ID | device tag |
| 8–11 | session start, Unix seconds | last ultrasound code heard |
| 12–15 | code index | sequence number |

Phase 0 payloads are deliberately readable so results can be checked by hand. The production apps
replace the student beacon with an Ascon-based rotating ID that reveals no identity (see the
Cryptography section of the requirements doc).

## Not in Phase 0

Registration, hardware keys, Ascon cryptography, registers, leave requests, Google Drive sync and
iOS. Those start in Phase 1, once the Phase 0 gate passes.
