package att.teacher

import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import att.android.ui.AppTheme
import att.android.ui.LocalStill
import androidx.compose.runtime.CompositionLocalProvider
import att.android.ui.Mark
import att.android.ui.MenuAction
import att.android.ui.Tone
import com.android.resources.NightMode
import org.junit.Rule
import org.junit.Test

/** Renders a screen in the app theme with animations at their end state. */
@androidx.compose.runtime.Composable
private fun Shot(dark: Boolean = false, content: @androidx.compose.runtime.Composable () -> Unit) =
    AppTheme(dark = dark) { CompositionLocalProvider(LocalStill provides true) { content() } }

/** Screenshots of every Teacher screen with sample data. Run: ./gradlew :teacher-app:recordPaparazziDebug */
class ScreensTest {

    @get:Rule
    val paparazzi = Paparazzi(deviceConfig = DeviceConfig.PIXEL_5, theme = "android:Theme.Material.Light.NoActionBar")

    private val names = listOf(
        "Asha Das" to "CU-24-0117", "Bikash Rongpi" to "CU-24-0121", "Chandni Terang" to "CU-24-0130",
        "Dipankar Hanse" to "CU-24-0142", "Esther Teronpi" to "CU-24-0150", "Farhan Ali" to "CU-24-0163",
        "Gitanjali Bey" to "CU-24-0171", "Himanshu Kro" to "CU-24-0188",
    )

    private val home = HomeUi(
        teacher = "Dr Meera Rao", problems = emptyList(), waitingLeave = 2,
        groups = listOf(
            Group("Semester 1, 2027", false, 1, listOf(
                Line(1, "Physics 101, section A", "42 students", trailing = "12 sessions"),
                Line(2, "Physics 101, section B", "38 students", trailing = "11 sessions"),
                Line(3, "Modern Physics Lab", "24 students", trailing = "6 sessions"),
            )),
            Group("Semester 2, 2026", true, 2, listOf(Line(4, "Mechanics", "40 students", trailing = "38 sessions"))),
        ),
    )

    private fun sampleAttendance() = AttendanceUi(
        course = "Physics 101, section A", running = true, elapsed = "6:42", present = 31, late = 3, total = 42,
        students = names.mapIndexed { i, (n, id) ->
            val m = when (i) { 0, 1, 4, 6 -> Mark.PRESENT; 2 -> Mark.LATE; 5 -> Mark.EXCUSED; else -> Mark.NONE }
            Line(i.toLong(), n, id + if (i == 7) ", no phone" else "", m)
        },
        notices = listOf("1 without a registered phone. Mark them by hand." to Tone.WARNING),
        status = "Signal on, sound playing, unknown beacons 0, leave inbox on", leaveWaiting = 1,
    )

    @Test fun home() = paparazzi.snapshot { Shot { HomeScreen(home, {}, {}, {}, {}, {}, {}, {}, {}) } }

    @Test fun homeEmpty() = paparazzi.snapshot {
        Shot { HomeScreen(HomeUi("Dr Meera Rao", listOf("Bluetooth is off. Turn it on."), 0, emptyList()), {}, {}, {}, {}, {}, {}, {}, {}) }
    }

    @Test fun course() = paparazzi.snapshot {
        Shot {
            CourseScreen(
                CourseUi("Physics 101, section A", "Semester 1, 2027", false,
                    students = names.mapIndexed { i, (n, id) ->
                        when (i) {
                            3 -> Line(i.toLong(), n, "$id. Waiting for your approval, Redmi Note 12", Mark.WAITING)
                            7 -> Line(i.toLong(), n, "$id. No phone yet", Mark.NONE)
                            else -> Line(i.toLong(), n, "$id. Phone registered, Samsung Galaxy A15", Mark.OK)
                        }
                    },
                    sessions = listOf(
                        Line(1, "Mon 11 Jan, 09:30", "36 present, 3 late, 3 absent"),
                        Line(2, "Wed 13 Jan, 09:30", "38 present, 1 late, 3 absent"),
                    ),
                    phonesOk = 6),
                {}, {}, {}, listOf(MenuAction("Settings") {}),
            )
        }
    }

    @Test fun session() = paparazzi.snapshot {
        Shot {
            SessionScreen(
                SessionUi("Physics 101, section A", "Wed 13 Jan, 09:30 to 10:25", false,
                    present = 4, late = 1, absent = 2, excused = 1, notMarked = 0, total = 8,
                    students = names.mapIndexed { i, (n, id) ->
                        when (i) {
                            2 -> Line(i.toLong(), n, "$id. Checked in 09:41", Mark.LATE)
                            3, 7 -> Line(i.toLong(), n, "$id. Not detected", Mark.ABSENT)
                            5 -> Line(i.toLong(), n, "$id. Leave: medical", Mark.EXCUSED)
                            6 -> Line(i.toLong(), n, "$id. Marked by hand: no smartphone", Mark.PRESENT)
                            else -> Line(i.toLong(), n, "$id. Checked in 09:3$i", Mark.PRESENT)
                        }
                    }),
                {}, {}, listOf(MenuAction("Share this session (CSV)") {}),
            )
        }
    }

    @Test fun registration() = paparazzi.snapshot {
        Shot {
            RegistrationScreen(
                RegistrationUi("Physics 101, section A", listOf("Bluetooth: on, 3 connected", "Classroom sound: playing"), null,
                    pending = listOf(
                        Line(1, "Asha Das (CU-24-0117)", "Samsung Galaxy A15", Mark.WAITING),
                        Line(2, "Bikash Rongpi (CU-24-0121)", "Redmi Note 12. Phone did not hear the classroom sound", Mark.WARN),
                        Line(3, "Chandni Terang (CU-24-0130)", "Realme C55", Mark.WAITING),
                    ),
                    events = listOf("Chandni Terang (CU-24-0130) registered", "Bikash Rongpi (CU-24-0121) registered, classroom sound not heard")),
                {}, {}, {},
            )
        }
    }

    @Test fun attendance() = paparazzi.snapshot { Shot { AttendanceScreen(sampleAttendance(), {}, {}, {}, {}, {}) } }

    @Test fun attendanceDark() {
        paparazzi.unsafeUpdateConfig(DeviceConfig.PIXEL_5.copy(nightMode = NightMode.NIGHT))
        paparazzi.snapshot { Shot(dark = true) { AttendanceScreen(sampleAttendance(), {}, {}, {}, {}, {}) } }
    }

    @Test fun leave() = paparazzi.snapshot {
        Shot {
            LeaveScreen(
                LeaveUi("Inbox: on",
                    waiting = listOf(
                        Line(1, "Asha Das", "Medical, 14 Jan to 15 Jan, Physics 101, section A", Mark.WAITING, "Photo"),
                        Line(2, "Farhan Ali", "Official duty, Left a session early", Mark.WAITING),
                    ),
                    decided = listOf(Line(3, "Esther Teronpi", "Personal, 8 Jan\nApproved, excused", Mark.EXCUSED))),
                {}, {},
            )
        }
    }

    @Test fun share() = paparazzi.snapshot {
        Shot {
            ShareScreen(ShareUi("Share list", "Physics 101, section A",
                "On the other teacher's phone: Teacher app, menu, Receive a student list. Their phone appears below with a code. Send only if both phones show the same code.",
                "Ready to send 42 students. Waiting for the other phone.", true,
                listOf(Line(0, "Code 482 917", "Tap if the other phone shows the same code", Mark.WAITING))), {}, {})
        }
    }
}
