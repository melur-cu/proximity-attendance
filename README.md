# Proximity attendance

A serverless classroom attendance system. The teacher's phone sends a Bluetooth call signal
and an ultrasound code; each student's phone answers with a short-lived Bluetooth beacon that
only the teacher's phone can recognise; the teacher's phone marks who is in the room and
confirms each student back over the same signal. Full requirements, UML and pipelines are in
the project's requirements doc.

**Status: Phase 2.** Phase 0 feasibility and Phase 1 (registration and check-in) work on real
phones. Phase 2 adds semesters, moving students between registers, leave requests and sharing
student lists between teachers. Google Drive sync comes next.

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

**Semesters and registers**

- Home → **+ New semester**, then **+ New course register** in it. Tap a semester to archive it
  (its registers become read-only but can still be exported).
- On a course: **Copy students to…** another register, **New register from this** (same settings,
  with or without the students), **Remove a student** (past attendance is kept), **Semester…**.

**Leave**

1. Student app → **Leave requests** → **+ Apply for leave**: teacher, course (or all), type, dates,
   reason, optional photo of a certificate. Requests up to 7 days late are accepted.
2. The request is delivered over Bluetooth, encrypted and signed, the next time the student checks
   in, or with **Send and check decisions now** near the teacher. After being marked present,
   **Leave this session early** sends a request at once.
3. Teacher app → **Leave requests** (also reachable during an attendance session): approve as
   **excused** (left out of the percentage) or **attendance granted** (counted present), ask for a
   document, or reject, with a comment. A warning appears past the course's leave limit.
4. Decisions reach the student's phone at its next check-in. Leave approved in advance covers
   sessions held later. **Record leave** on a course enters leave from a paper certificate.

**Sharing a student list with another teacher**

1. Teacher A: course → **Share list with a teacher** → pick students.
2. Teacher B: home → **Receive a student list** → tap A's phone.
3. Both phones show a 6-digit code. B taps **It matches**, A taps **Yes, send** only if the codes
   are the same. B saves the list into a new or existing register.
4. Students then register their phones with teacher B in B's first class.

## What Phase 1 includes

| Area | Done in Phase 1 |
| --- | --- |
| Cryptography | Ascon-AEAD128, Hash256, XOF128, CXOF128 ported from the reference code and checked against all official test vectors; P-256 ECDH and ECDSA |
| Registration | Signed request from a hardware-backed key, classroom sound as room proof, ECDH beacon secret, approve all / one by one, same phone reused across courses, new phone flagged |
| Check-in | Call signal + ultrasound, rotating beacon tags (Ascon) that reveal no identity, two-sighting rule, late threshold, signal-strength limit, masked acknowledgement bits |
| Student phone | Beacon secrets locked by fingerprint or face (60 s after confirming), background notification, boot re-arm, confirmed-attendance history |
| Teacher phone | Course registers, roster, manual marks with reasons, headcount, CSV export, audit log chained with Ascon-Hash256 and checkable from the app |

Phase 2 adds semesters, migration, leave requests (encrypted with Ascon-AEAD128 using a key
derived from the beacon secret, signed with the student's hardware key) and list sharing
(P-256 ECDH, 6-digit code, Ascon-AEAD128).

Not yet: Google Drive sync and recovery, sharing phone registrations between teachers (lists
only for now), attestation checks, database encryption (SQLCipher), QR fallback, iOS.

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
| `A7 76` | Teacher | teacher tag (4); connectable leave inbox, GATT service `a7761000-…` |
| `A7 77` | Teacher | teacher tag (4) ‖ share session (4); connectable list share, GATT service `a7771000-…` |

Acknowledgement bit for a student = acknowledged XOR Ascon-CXOF128("ATT-ACK-1", secret ‖ session ‖ epoch),
so only that student can read it. The student's roster index picks the page (32 students per page).

Ultrasound: 4-FSK at 18.0–19.125 kHz with a 19.5 kHz sync tone, 32-bit code + CRC-8, new code
every 5 seconds. Details in `core/src/main/kotlin/att/core/Ultrasound.kt`.

## Interface

Both apps use Jetpack Compose with Material 3 and a shared "register book" style (in `android-common/ui`):

- **Type:** Atkinson Hyperlegible, a font made to keep characters like 0/O and 1/l apart (SIL Open Font License).
- **Colour:** ink navy on paper. Green means present, amber late, red absent and slate excused. Every state also has a margin mark (✓, L, A, E, G), so it doesn't depend on colour alone.
- **Layout:** one main action at the bottom of each screen; less common actions sit in the ⋮ menu.
- **Dark theme:** follows the phone setting.
- **Motion:** only the student check-in ring moves. It breathes while checking in, then fills with a tick when marked present, or shows a cross if the teacher's phone did not confirm.

CI renders every screen with Paparazzi and pushes the PNGs to the `screenshots` branch, so you can review the look without a phone.
