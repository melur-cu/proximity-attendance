# Phase 0 test plan

Goal: decide whether ultrasound plus student-phone beacons work well enough on real phones in a
real classroom to build the full system on (Gate 0 in the development pipeline). If a test fails,
the result tells us which fallback to design around: Bluetooth-only, or QR-first.

## Before testing

- Install `phase0-lab.apk` from the **phase0-latest** release on every phone.
- On every phone: open the app, tap **Grant permissions**, turn on Bluetooth and Location.
- Phone clocks on automatic network time (the background test compares clocks).
- On every phone, tap **Share this phone's report** and collect the reports. These say whether the
  phone claims near-ultrasound speaker and microphone support and can send BLE advertisements.
- Prepare a sheet: tag, phone brand and model, Android version, position in the room.

Teacher phone: front of the room, on the desk, speaker facing the class, media volume at maximum.

## Tests

| # | Test | How | Pass |
| --- | --- | --- | --- |
| A | Phone survey | Collect every phone's report | Know which phones can advertise and which claim ultrasound support |
| B | Ultrasound range | Teacher starts a session at **high** loudness. Students at front, middle and back rows start Student mode. Note "Codes decoded" and "first after" on each student. Repeat at **medium** | At high loudness, at least 90% of phones decode a code within 10 s, including the back row of a room up to about 15 m |
| C | Walls | Two student phones outside the room: one in the corridor with the door closed, one in the next room. Run for 60 s | No ultrasound codes decoded outside (Bluetooth may still be seen; that is expected) |
| D | Crowd | As many student phones as possible start within the same minute. Read "Time to see 50% / 90% / all" on the teacher phone | 90% of phones seen within 30 s, all within 60 s; target 150+ phones before Gate 0 |
| E | Noise | Repeat B during normal classroom noise: talking, fan, projector | At least 80% of phones decode within 15 s |
| F | Background wake | On 10+ student phones tap **Arm**, lock the phone. Teacher starts a new session. Note whether a notification arrives and the delay logged | At least 90% notified within 10 s (target CHK-15) |
| G | Bluetooth only | Teacher sets **Ultrasound: off**. Compare max RSSI of phones inside the room with phones in the corridor and next room | Tells us whether a signal-strength limit alone could stand in for ultrasound; no pass mark |

## What to send back

- Teacher **Share results** CSV for each test run, named with the test letter (for example `D-crowd-run1.csv`).
- Student **Share log** from any phone that failed to decode, could not advertise, or missed the wake notification.
- The phone sheet with tags, models and positions.

## Reading the teacher screen

- **Phones seen**: student beacons heard at least once.
- **Carrying a valid ultrasound code**: beacons whose code matched one played in the last 15-20 s.
  A phone seen but never valid either cannot hear the ultrasound or is outside the room.
- **heard ultrasound** but not valid: the phone decoded something that did not match (should be 0;
  report it if not).
- **first / valid** columns: seconds after the session started when the phone was first seen, and
  first seen carrying a valid code.
- **rssi / max**: Bluetooth signal strength in dBm. Closer to 0 is stronger.

## Reading the student screen

- **Ultrasound level**: strongest of the five ultrasound tones over the last 10 ms, in dB of full scale.
  Higher is stronger. Note it with and without the teacher session running: the gap shows how much
  margin the phone has over background noise.
- **quality**: how much stronger the sync tone was than the data tones during sync. The decoder needs at
  least 4; higher means a cleaner signal.
- **Beacon**: "this phone cannot send BLE advertisements" means the phone cannot be a student
  phone in this design (choke point 11); the teacher would mark it manually.
