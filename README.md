# Proximity attendance

A serverless classroom attendance system. The teacher's phone sends a Bluetooth call signal
and an ultrasound code; each student's phone answers with a short-lived Bluetooth beacon that
only the teacher's phone can recognise; the teacher's phone marks who is in the room and
confirms each student back over the same signal. Full requirements, UML and pipelines are in
the project's requirements doc.

**Status: Phase 1 (core prototype).** Phase 0 feasibility tests passed on the phones tried so far.

## Get the apps

Every push to `main` builds the apps on GitHub Actions and attaches them to the
[**latest** release](../../releases/tag/latest):

| File | Install on |
| --- | --- |
| `attendance-teacher.apk` | The teacher's phone |
| `attendance-student.apk` | Every student's phone |

Android 9 or later. Allow "install unknown apps" for your browser when asked. The Phase 0 test
app stays available on the [phase0-latest](../../releases/tag/phase0-latest) release.

## How it works in class

**Once per term, registration (first lecture)**

1. Teacher app: set your name → **+ New course register** → open it → **Register phones**.
2. Student app: enter college ID and name → **Register with a teacher** → tap the teacher →
   **Register** → confirm with fingerprint or face.
3. Teacher: count the students who registered, then **Approve all** (or **One by one** for
   flagged ones: phone did not hear the classroom sound, or a new phone).

**Every class, attendance**

1. Teacher: open the course → **Start attendance**. Media volume at maximum.
2. Students get a notification "Attendance started"; tap it (or open the app → **Check in now**)
   and confirm with fingerprint or face.
3. The student's screen shows **Marked present** once the teacher's phone confirms it.
4. Teacher: tap any student to mark by hand with a reason (no phone, phone broken, other).
   **Headcount** compares the number in the room with the number marked. **End session**
   records everyone else as absent.
5. **Share attendance (CSV)** on the course screen exports the register.

## What Phase 1 includes

| Area | Done in Phase 1 |
| --- | --- |
| Cryptography | Ascon-AEAD128, Hash256, XOF128, CXOF128 ported from the reference code and checked against all official test vectors; P-256 ECDH and ECDSA |
| Registration | Signed request from a hardware-backed key, classroom sound as room proof, ECDH beacon secret, approve all / one by one, same phone reused across courses, new phone flagged |
| Check-in | Call signal + ultrasound, rotating beacon tags (Ascon) that reveal no identity, two-sighting rule, late threshold, signal-strength limit, masked acknowledgement bits |
| Student phone | Beacon secrets locked by fingerprint or face (60 s after confirming), background notification, boot re-arm, confirmed-attendance history |
| Teacher phone | Course registers, roster, manual marks with reasons, headcount, CSV export, audit log chained with Ascon-Hash256 and checkable from the app |

Not yet (Phase 2 and later): semesters and migration, leave requests, Google Drive sync and
recovery, teacher-to-teacher sharing, attestation checks, database encryption (SQLCipher),
QR fallback, iOS.

## Repository layout

| Path | What it is |
| --- | --- |
| `core/` | Pure Kotlin, unit-tested on the JVM: Ascon, ultrasound modem, wire formats, key derivations, registration messages, beacon matcher, acknowledgement board. |
| `android-common/` | Android library shared by all apps: Bluetooth advertiser and scanners, ultrasound player and listener, UI helpers. |
| `teacher-app/` | Teacher app. |
| `student-app/` | Student app. |
| `phase0-lab/` | Phase 0 feasibility test app. |
| `tools/sim/` | Python reference model of the ultrasound modem. |
| `docs/` | Phase 0 test plan. |

No third-party libraries are used in the apps: only the Android framework and the Kotlin
standard library.

## Building locally

JDK 17 and Android Studio (Ladybug or later) or the Android SDK with platform 35.

```bash
./gradlew :core:test                                        # unit tests, including Ascon KATs
./gradlew :teacher-app:assembleDebug :student-app:assembleDebug
```

## Over-the-air formats

Every Bluetooth payload is one 128-bit service UUID in a legacy advertisement.

| Prefix | Sent by | Layout |
| --- | --- | --- |
| `A7 73` | Student | 14-byte beacon tag = Ascon-CXOF128("ATT-BEACON-1", secret ‖ session ‖ code) |
| `A7 74` | Teacher | teacher tag (4) ‖ session (4) ‖ epoch (1) ‖ page (1) ‖ 32 acknowledgement bits |
| `A7 75` | Teacher | teacher tag (4) ‖ registration session (4); connectable, GATT service `a7751000-…` |

Acknowledgement bit for a student = acknowledged XOR Ascon-CXOF128("ATT-ACK-1", secret ‖ session ‖ epoch),
so only that student can read it. The student's roster index picks the page (32 students per page).

Ultrasound: 4-FSK at 18.0–19.125 kHz with a 19.5 kHz sync tone, 32-bit code + CRC-8, new code
every 5 seconds. Details in `core/src/main/kotlin/att/core/Ultrasound.kt`.
