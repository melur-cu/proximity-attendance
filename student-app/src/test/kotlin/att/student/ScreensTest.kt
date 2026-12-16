package att.student

import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import att.android.ui.AppTheme
import att.android.ui.Mark
import att.android.ui.RingState
import att.android.ui.Tone
import com.android.resources.NightMode
import org.junit.Rule
import org.junit.Test

/** Screenshots of every Student screen with sample data. Run: ./gradlew :student-app:recordPaparazziDebug */
class ScreensTest {

    @get:Rule
    val paparazzi = Paparazzi(deviceConfig = DeviceConfig.PIXEL_5, theme = "android:Theme.Material.Light.NoActionBar")

    private val home = HomeUi(
        who = "Asha Das, CU-24-0117", notices = emptyList(),
        teachers = listOf(
            Row(1, "Dr Meera Rao", "Physics 101, section A, Modern Physics Lab\nRegistered 4 Jan 2027", Mark.OK),
            Row(2, "Prof. Jonali Saikia", "Mathematics II\nRegistered 5 Jan 2027", Mark.OK),
        ),
        history = listOf(
            Row(1, "Dr Meera Rao", "Wed 13 Jan, 09:31"),
            Row(2, "Prof. Jonali Saikia", "Tue 12 Jan, 11:02"),
            Row(3, "Dr Meera Rao", "Mon 11 Jan, 09:30"),
        ),
        leaveWaiting = 1,
    )

    @Test fun home() = paparazzi.snapshot { AppTheme { HomeScreen(home, {}, {}, {}, {}, {}) } }

    @Test fun homeNew() = paparazzi.snapshot {
        AppTheme {
            HomeScreen(HomeUi("Not set up yet", listOf("Add your college ID and name from the menu first." to Tone.WARNING),
                emptyList(), emptyList(), 0), {}, {}, {}, {}, {})
        }
    }

    @Test fun register() = paparazzi.snapshot {
        AppTheme {
            RegisterScreen(RegisterUi("Tap your teacher's phone.", false, null,
                listOf(Row(1, "Teacher phone 3fa2c19e", "Signal -61 dBm. The name appears when you tap.", Mark.WAITING))), {}, {})
        }
    }

    @Test fun checkInWorking() = paparazzi.snapshot {
        AppTheme {
            CheckInScreen(CheckInUi(RingState.WORKING, "Checking in", listOf("Dr Meera Rao", "Classroom sound heard"),
                emptyList(), null, false), {}, {})
        }
    }

    @Test fun checkInDone() = paparazzi.snapshot {
        AppTheme {
            CheckInScreen(CheckInUi(RingState.DONE, "Marked present", listOf("Dr Meera Rao has your attendance.", "Wed 13 Jan, 09:31"),
                emptyList(), "Leave: decisions updated.", true), {}, {})
        }
    }

    @Test fun checkInDoneDark() {
        paparazzi.unsafeUpdateConfig(DeviceConfig.PIXEL_5.copy(nightMode = NightMode.NIGHT))
        paparazzi.snapshot {
            AppTheme(dark = true) {
                CheckInScreen(CheckInUi(RingState.DONE, "Marked present", listOf("Dr Meera Rao has your attendance.", "Wed 13 Jan, 09:31"),
                    emptyList(), null, true), {}, {})
            }
        }
    }

    @Test fun checkInFailed() = paparazzi.snapshot {
        AppTheme {
            CheckInScreen(CheckInUi(RingState.FAILED, "Not confirmed",
                listOf("Your teacher's phone did not confirm you. Ask your teacher to mark you by hand."), emptyList(), null, false), {}, {})
        }
    }

    @Test fun leave() = paparazzi.snapshot {
        AppTheme {
            LeavesScreen(LeavesUi(null, listOf(
                Row(1, "Medical, 2027-01-14 to 2027-01-15", "Dr Meera Rao, Physics 101, section A\nWaiting to deliver (open the app near your teacher)", Mark.NONE),
                Row(2, "Official duty, 2027-01-08", "Prof. Jonali Saikia\nApproved: attendance granted", Mark.GRANTED),
                Row(3, "Personal, 2027-01-05", "Dr Meera Rao\nRejected: Please speak to me after class", Mark.ABSENT),
            )), {}, {}, {})
        }
    }
}
