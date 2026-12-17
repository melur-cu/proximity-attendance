package att.teacher

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import att.core.Ascon
import att.core.EcKeys
import java.nio.ByteBuffer

/** Teacher identity: a display name and a random 4-byte tag carried in every call signal. */
object Teacher {
    private fun p(ctx: Context) = ctx.getSharedPreferences("teacher", Context.MODE_PRIVATE)

    fun name(ctx: Context): String = p(ctx).getString("name", "") ?: ""
    fun setName(ctx: Context, name: String) = p(ctx).edit().putString("name", name).apply()

    fun tag(ctx: Context): Int {
        var t = p(ctx).getInt("tag", 0)
        if (t == 0) {
            t = EcKeys.randomInt()
            p(ctx).edit().putInt("tag", t).apply()
        }
        return t
    }
}

data class Course(
    val id: Long, val name: String, val lateAfterMin: Int, val rssiLimit: Int,
    val semesterId: Long?, val grantedLeaveLimit: Int, val archived: Boolean,
)
data class Semester(val id: Long, val name: String, val archived: Boolean)

/** A leave request as the teacher sees it (LV-6). */
data class LeaveRow(
    val id: Long, val requestId: Long, val student: Student, val type: String, val fromDay: Int, val toDay: Int,
    val sessionTag: Int, val courseName: String, val reason: String, val hasPhoto: Boolean, val receivedAt: Long,
    val decision: Int, val countsAs: Int, val comment: String, val byTeacher: Boolean,
)
data class Student(val id: Long, val collegeId: String, val name: String)

/** A student in a course with their phone status. [secret] is set only for an approved, active phone. */
data class RosterEntry(val student: Student, val phone: String?, val approved: Boolean, val pending: Boolean, val secret: ByteArray?)

data class PendingRegistration(
    val id: Long, val student: Student, val phoneModel: String, val heardRoom: Boolean, val phoneChange: Boolean,
)

/** One student's line in a past session; status is null when nothing was recorded yet. */
data class SessionMark(val student: Student, val status: String?, val method: String?, val firstSeen: Long?, val reason: String?)

data class SessionRow(val id: Long, val courseId: Long, val startedAt: Long, val endedAt: Long?, val present: Int, val late: Int, val absent: Int)

/**
 * The teacher phone's database (DAT-1). Phase 1 keeps a subset of the full schema; the
 * student row id doubles as the roster index used in acknowledgement pages (DB-3).
 * Encryption at rest (SQLCipher) comes in Phase 3; until then Android's file-based
 * encryption protects it.
 */
private const val COURSE_SELECT = """SELECT c.id, c.name, c.late_after_min, c.rssi_limit, c.semester_id, c.granted_leave_limit,
              COALESCE((SELECT archived FROM semester m WHERE m.id = c.semester_id), 0) FROM course c"""

class Db(ctx: Context) : SQLiteOpenHelper(ctx, "attendance.db", null, 2) {

    override fun onCreate(db: SQLiteDatabase) {
        createV1(db)
        upgradeTo2(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) upgradeTo2(db)
    }

    private fun createV1(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE course (id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL,
            created_at INTEGER NOT NULL, late_after_min INTEGER NOT NULL DEFAULT 10, rssi_limit INTEGER NOT NULL DEFAULT -100)""")
        db.execSQL("""CREATE TABLE student (id INTEGER PRIMARY KEY AUTOINCREMENT, college_id TEXT NOT NULL UNIQUE, name TEXT NOT NULL)""")
        db.execSQL("""CREATE TABLE enrollment (course_id INTEGER NOT NULL, student_id INTEGER NOT NULL, added_at INTEGER NOT NULL,
            PRIMARY KEY (course_id, student_id))""")
        db.execSQL("""CREATE TABLE registration (id INTEGER PRIMARY KEY AUTOINCREMENT, student_id INTEGER NOT NULL,
            sign_pub BLOB NOT NULL, beacon_secret BLOB NOT NULL, phone_model TEXT, heard_room INTEGER NOT NULL,
            registered_at INTEGER NOT NULL, approved INTEGER NOT NULL DEFAULT 0, revoked_at INTEGER)""")
        db.execSQL("CREATE INDEX registration_student ON registration(student_id)")
        db.execSQL("""CREATE TABLE session (id INTEGER PRIMARY KEY AUTOINCREMENT, course_id INTEGER NOT NULL, tag INTEGER NOT NULL,
            started_at INTEGER NOT NULL, ended_at INTEGER)""")
        db.execSQL("""CREATE TABLE attendance (session_id INTEGER NOT NULL, student_id INTEGER NOT NULL, status TEXT NOT NULL,
            method TEXT NOT NULL, first_seen INTEGER, best_rssi INTEGER, reason TEXT, PRIMARY KEY (session_id, student_id))""")
        db.execSQL("CREATE INDEX attendance_student ON attendance(student_id)")
        db.execSQL("""CREATE TABLE audit (id INTEGER PRIMARY KEY AUTOINCREMENT, at INTEGER NOT NULL, action TEXT NOT NULL,
            detail TEXT NOT NULL, prev_hash BLOB NOT NULL, hash BLOB NOT NULL)""")
    }

    /** Version 2: semesters (CRS-1 to CRS-9), removed students (CRS-7), leave requests (LV-1 to LV-14). */
    private fun upgradeTo2(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE semester (id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL, archived INTEGER NOT NULL DEFAULT 0, created_at INTEGER NOT NULL)")
        db.execSQL("ALTER TABLE course ADD COLUMN semester_id INTEGER")
        db.execSQL("ALTER TABLE course ADD COLUMN granted_leave_limit INTEGER NOT NULL DEFAULT 5")
        db.execSQL("ALTER TABLE enrollment ADD COLUMN removed_at INTEGER")
        db.execSQL("""CREATE TABLE leave_request (id INTEGER PRIMARY KEY AUTOINCREMENT, request_id INTEGER NOT NULL,
            student_id INTEGER NOT NULL, leave_type TEXT NOT NULL, from_day INTEGER NOT NULL, to_day INTEGER NOT NULL,
            session_tag INTEGER NOT NULL DEFAULT 0, course_name TEXT NOT NULL DEFAULT '', reason TEXT NOT NULL DEFAULT '',
            certificate BLOB, received_at INTEGER NOT NULL, decision INTEGER NOT NULL DEFAULT 0,
            counts_as INTEGER NOT NULL DEFAULT 0, comment TEXT NOT NULL DEFAULT '', decided_at INTEGER,
            by_teacher INTEGER NOT NULL DEFAULT 0, UNIQUE (student_id, request_id))""")
        db.execSQL("CREATE INDEX leave_student ON leave_request(student_id)")
    }

    // ---- courses ----

    private fun courseOf(it: Cursor) = Course(it.getLong(0), it.getString(1), it.getInt(2), it.getInt(3),
        if (it.isNull(4)) null else it.getLong(4), it.getInt(5), it.getInt(6) == 1)

    fun courses(): List<Course> = readableDatabase.rawQuery("$COURSE_SELECT ORDER BY c.name", null)
        .use { c -> c.map { courseOf(it) } }

    fun course(id: Long): Course? = readableDatabase.rawQuery("$COURSE_SELECT WHERE c.id = ?", arrayOf(id.toString()))
        .use { c -> c.map { courseOf(it) }.firstOrNull() }

    fun addCourse(name: String, semesterId: Long? = null): Long {
        val id = writableDatabase.insert("course", null, ContentValues().apply {
            put("name", name); put("created_at", System.currentTimeMillis())
            if (semesterId != null) put("semester_id", semesterId)
        })
        audit("course_created", "$id $name semester=$semesterId")
        return id
    }

    fun setCourseSettings(id: Long, lateAfterMin: Int, rssiLimit: Int, grantedLeaveLimit: Int) {
        writableDatabase.update("course", ContentValues().apply {
            put("late_after_min", lateAfterMin); put("rssi_limit", rssiLimit); put("granted_leave_limit", grantedLeaveLimit)
        }, "id = ?", arrayOf(id.toString()))
        audit("course_settings", "$id late=$lateAfterMin rssi=$rssiLimit granted_limit=$grantedLeaveLimit")
    }

    /** New register copying settings from [from], optionally with its current students (CRS-8). */
    fun copyCourse(from: Long, name: String, semesterId: Long?, withStudents: Boolean): Long {
        val src = course(from) ?: return -1
        val id = addCourse(name, semesterId)
        setCourseSettings(id, src.lateAfterMin, src.rssiLimit, src.grantedLeaveLimit)
        if (withStudents) migrate(from, id, roster(from).map { it.student.id })
        return id
    }

    fun setCourseSemester(courseId: Long, semesterId: Long?) {
        writableDatabase.update("course", ContentValues().apply {
            if (semesterId == null) putNull("semester_id") else put("semester_id", semesterId)
        }, "id = ?", arrayOf(courseId.toString()))
        audit("course_semester", "course=$courseId semester=$semesterId")
    }

    // ---- semesters (CRS-1, CRS-3, CRS-9) ----

    fun semesters(): List<Semester> = readableDatabase.rawQuery(
        "SELECT id, name, archived FROM semester ORDER BY created_at DESC", null
    ).use { c -> c.map { Semester(it.getLong(0), it.getString(1), it.getInt(2) == 1) } }

    fun addSemester(name: String): Long {
        val id = writableDatabase.insert("semester", null, ContentValues().apply {
            put("name", name); put("created_at", System.currentTimeMillis())
        })
        audit("semester_created", "$id $name")
        return id
    }

    fun setArchived(semesterId: Long, archived: Boolean) {
        writableDatabase.update("semester", ContentValues().apply { put("archived", if (archived) 1 else 0) },
            "id = ?", arrayOf(semesterId.toString()))
        audit(if (archived) "semester_archived" else "semester_unarchived", "$semesterId")
    }

    // ---- migration and removal (CRS-5 to CRS-7) ----

    /** Copies students into [to]; returns how many were new there. Attendance is not copied. */
    fun migrate(from: Long, to: Long, studentIds: List<Long>): Int {
        val db = writableDatabase
        var added = 0
        db.beginTransaction()
        try {
            for (sid in studentIds) {
                val existing = db.rawQuery("SELECT removed_at FROM enrollment WHERE course_id = ? AND student_id = ?",
                    arrayOf(to.toString(), sid.toString())).use { if (it.moveToFirst()) (if (it.isNull(0)) 0 else 1) else -1 }
                when (existing) {
                    -1 -> {
                        db.insert("enrollment", null, ContentValues().apply {
                            put("course_id", to); put("student_id", sid); put("added_at", System.currentTimeMillis())
                        })
                        added++
                    }
                    1 -> {
                        db.update("enrollment", ContentValues().apply { putNull("removed_at") },
                            "course_id = ? AND student_id = ?", arrayOf(to.toString(), sid.toString()))
                        added++
                    }
                }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        audit("students_migrated", "from=$from to=$to selected=${studentIds.size} added=$added")
        return added
    }

    fun removeStudent(courseId: Long, studentId: Long) {
        writableDatabase.update("enrollment", ContentValues().apply { put("removed_at", System.currentTimeMillis()) },
            "course_id = ? AND student_id = ?", arrayOf(courseId.toString(), studentId.toString()))
        audit("student_removed", "course=$courseId student=$studentId")
    }

    // ---- students and enrollment ----

    fun studentByCollegeId(collegeId: String): Student? = readableDatabase.rawQuery(
        "SELECT id, college_id, name FROM student WHERE college_id = ?", arrayOf(collegeId)
    ).use { c -> c.map { Student(it.getLong(0), it.getString(1), it.getString(2)) }.firstOrNull() }

    /** Finds or creates the student and enrolls them in [courseId]. */
    fun enroll(courseId: Long, collegeId: String, name: String): Student {
        val db = writableDatabase
        var s = studentByCollegeId(collegeId)
        if (s == null) {
            val id = db.insert("student", null, ContentValues().apply { put("college_id", collegeId); put("name", name) })
            s = Student(id, collegeId, name)
        }
        db.insertWithOnConflict("enrollment", null, ContentValues().apply {
            put("course_id", courseId); put("student_id", s.id); put("added_at", System.currentTimeMillis())
        }, SQLiteDatabase.CONFLICT_IGNORE)
        db.update("enrollment", ContentValues().apply { putNull("removed_at") },
            "course_id = ? AND student_id = ?", arrayOf(courseId.toString(), s.id.toString()))
        return s
    }

    fun roster(courseId: Long): List<RosterEntry> = readableDatabase.rawQuery(
        """SELECT s.id, s.college_id, s.name,
              (SELECT phone_model FROM registration r WHERE r.student_id = s.id AND r.revoked_at IS NULL ORDER BY r.id DESC LIMIT 1),
              (SELECT approved FROM registration r WHERE r.student_id = s.id AND r.revoked_at IS NULL ORDER BY r.id DESC LIMIT 1),
              (SELECT beacon_secret FROM registration r WHERE r.student_id = s.id AND r.revoked_at IS NULL AND r.approved = 1 ORDER BY r.id DESC LIMIT 1)
           FROM enrollment e JOIN student s ON s.id = e.student_id
           WHERE e.course_id = ? AND e.removed_at IS NULL ORDER BY s.name""", arrayOf(courseId.toString())
    ).use { c ->
        c.map {
            val approvedFlag = if (it.isNull(4)) -1 else it.getInt(4)
            RosterEntry(
                Student(it.getLong(0), it.getString(1), it.getString(2)),
                if (it.isNull(3)) null else it.getString(3),
                approved = approvedFlag == 1,
                pending = approvedFlag == 0,
                secret = if (it.isNull(5)) null else it.getBlob(5),
            )
        }
    }

    // ---- phone registrations ----

    enum class PhoneKind { NEW_STUDENT, SAME_PHONE, NEW_PHONE }

    /**
     * Saves a phone registration. A phone the teacher already approved for this student
     * (same signing key, for example registering for a second course) is approved at once;
     * anything else waits for approval. Returns which case it was.
     */
    fun addRegistration(studentId: Long, signPub: ByteArray, secret: ByteArray, phoneModel: String, heardRoom: Boolean): PhoneKind {
        val db = writableDatabase
        val active = db.rawQuery(
            "SELECT id, sign_pub FROM registration WHERE student_id = ? AND approved = 1 AND revoked_at IS NULL",
            arrayOf(studentId.toString())
        ).use { c -> c.map { it.getLong(0) to it.getBlob(1) } }
        val kind = when {
            active.isEmpty() -> PhoneKind.NEW_STUDENT
            active.any { it.second.contentEquals(signPub) } -> PhoneKind.SAME_PHONE
            else -> PhoneKind.NEW_PHONE
        }
        val now = System.currentTimeMillis()
        db.beginTransaction()
        try {
            // A repeat request replaces the student's earlier pending one.
            db.delete("registration", "student_id = ? AND approved = 0", arrayOf(studentId.toString()))
            if (kind == PhoneKind.SAME_PHONE) {
                db.update("registration", ContentValues().apply { put("revoked_at", now) },
                    "student_id = ? AND approved = 1 AND revoked_at IS NULL", arrayOf(studentId.toString()))
            }
            db.insert("registration", null, ContentValues().apply {
                put("student_id", studentId); put("sign_pub", signPub); put("beacon_secret", secret)
                put("phone_model", phoneModel); put("heard_room", if (heardRoom) 1 else 0)
                put("registered_at", now); put("approved", if (kind == PhoneKind.SAME_PHONE) 1 else 0)
            })
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        audit("registration_received", "student=$studentId model=$phoneModel room=$heardRoom kind=$kind")
        return kind
    }

    fun pendingRegistrations(courseId: Long): List<PendingRegistration> = readableDatabase.rawQuery(
        """SELECT r.id, s.id, s.college_id, s.name, r.phone_model, r.heard_room,
              (SELECT COUNT(*) FROM registration o WHERE o.student_id = s.id AND o.approved = 1 AND o.revoked_at IS NULL)
           FROM registration r JOIN student s ON s.id = r.student_id
           JOIN enrollment e ON e.student_id = s.id AND e.course_id = ? AND e.removed_at IS NULL
           WHERE r.approved = 0 AND r.revoked_at IS NULL ORDER BY s.name""", arrayOf(courseId.toString())
    ).use { c ->
        c.map {
            PendingRegistration(it.getLong(0), Student(it.getLong(1), it.getString(2), it.getString(3)),
                it.getString(4) ?: "", it.getInt(5) == 1, it.getInt(6) > 0)
        }
    }

    /** Approves pending registrations; any older active phone of the same student is revoked (REG-12). */
    fun approve(ids: List<Long>) {
        val db = writableDatabase
        val now = System.currentTimeMillis()
        db.beginTransaction()
        try {
            for (id in ids) {
                val studentId = db.rawQuery("SELECT student_id FROM registration WHERE id = ?", arrayOf(id.toString()))
                    .use { if (it.moveToFirst()) it.getLong(0) else null } ?: continue
                db.update("registration", ContentValues().apply { put("revoked_at", now) },
                    "student_id = ? AND approved = 1 AND revoked_at IS NULL", arrayOf(studentId.toString()))
                db.update("registration", ContentValues().apply { put("approved", 1) }, "id = ?", arrayOf(id.toString()))
                audit("registration_approved", "registration=$id student=$studentId")
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun reject(id: Long) {
        writableDatabase.update("registration", ContentValues().apply { put("revoked_at", System.currentTimeMillis()) },
            "id = ?", arrayOf(id.toString()))
        audit("registration_rejected", "registration=$id")
    }

    // ---- sessions and attendance ----

    fun startSession(courseId: Long, tag: Int, startedAt: Long): Long {
        val id = writableDatabase.insert("session", null, ContentValues().apply {
            put("course_id", courseId); put("tag", tag); put("started_at", startedAt)
        })
        audit("session_started", "session=$id course=$courseId")
        return id
    }

    /** Ends the session; enrolled students with no record are marked absent. */
    fun endSession(sessionId: Long, courseId: Long) {
        val db = writableDatabase
        db.execSQL(
            """INSERT OR IGNORE INTO attendance (session_id, student_id, status, method)
               SELECT ?, student_id, 'absent', 'none' FROM enrollment WHERE course_id = ? AND removed_at IS NULL""",
            arrayOf<Any>(sessionId, courseId)
        )
        db.update("session", ContentValues().apply { put("ended_at", System.currentTimeMillis()) }, "id = ?", arrayOf(sessionId.toString()))
        audit("session_ended", "session=$sessionId")
        // Leave approved in advance covers this session too (LV-7).
        for (l in leaves(onlyPending = false).filter { it.decision == att.core.LeaveDecision.APPROVED }) applyLeave(l)
    }

    /** Records a beacon check-in; never overwrites an existing record. */
    fun markDetected(sessionId: Long, studentId: Long, status: String, firstSeen: Long, rssi: Int) {
        writableDatabase.insertWithOnConflict("attendance", null, ContentValues().apply {
            put("session_id", sessionId); put("student_id", studentId); put("status", status)
            put("method", "beacon"); put("first_seen", firstSeen); put("best_rssi", rssi)
        }, SQLiteDatabase.CONFLICT_IGNORE)
    }

    /** Manual mark by the teacher (TCH-5); always logged. */
    fun markManual(sessionId: Long, studentId: Long, status: String, reason: String) {
        writableDatabase.insertWithOnConflict("attendance", null, ContentValues().apply {
            put("session_id", sessionId); put("student_id", studentId); put("status", status)
            put("method", "manual"); put("reason", reason)
        }, SQLiteDatabase.CONFLICT_REPLACE)
        audit("manual_mark", "session=$sessionId student=$studentId status=$status reason=$reason")
    }

    fun attendance(sessionId: Long): Map<Long, String> = readableDatabase.rawQuery(
        "SELECT student_id, status FROM attendance WHERE session_id = ?", arrayOf(sessionId.toString())
    ).use { c -> c.map { it.getLong(0) to it.getString(1) }.toMap() }

    fun sessions(courseId: Long): List<SessionRow> = readableDatabase.rawQuery(
        """SELECT id, course_id, started_at, ended_at,
              (SELECT COUNT(*) FROM attendance a WHERE a.session_id = s.id AND a.status = 'present'),
              (SELECT COUNT(*) FROM attendance a WHERE a.session_id = s.id AND a.status = 'late'),
              (SELECT COUNT(*) FROM attendance a WHERE a.session_id = s.id AND a.status = 'absent')
           FROM session s WHERE course_id = ? ORDER BY started_at DESC""", arrayOf(courseId.toString())
    ).use { c -> c.map { SessionRow(it.getLong(0), it.getLong(1), it.getLong(2), if (it.isNull(3)) null else it.getLong(3), it.getInt(4), it.getInt(5), it.getInt(6)) } }

    fun session(id: Long): SessionRow? = readableDatabase.rawQuery(
        """SELECT id, course_id, started_at, ended_at,
              (SELECT COUNT(*) FROM attendance a WHERE a.session_id = s.id AND a.status = 'present'),
              (SELECT COUNT(*) FROM attendance a WHERE a.session_id = s.id AND a.status = 'late'),
              (SELECT COUNT(*) FROM attendance a WHERE a.session_id = s.id AND a.status = 'absent')
           FROM session s WHERE id = ?""", arrayOf(id.toString())
    ).use { c -> c.map { SessionRow(it.getLong(0), it.getLong(1), it.getLong(2), if (it.isNull(3)) null else it.getLong(3), it.getInt(4), it.getInt(5), it.getInt(6)) }.firstOrNull() }

    /**
     * Everyone in one session: students with a record (including any removed from the course
     * since), plus students still enrolled who have no record yet.
     */
    fun sessionMarks(sessionId: Long, courseId: Long): List<SessionMark> = readableDatabase.rawQuery(
        """SELECT s.id, s.college_id, s.name, a.status, a.method, a.first_seen, a.reason
             FROM attendance a JOIN student s ON s.id = a.student_id WHERE a.session_id = ?
           UNION ALL
           SELECT s.id, s.college_id, s.name, NULL, NULL, NULL, NULL
             FROM enrollment e JOIN student s ON s.id = e.student_id
            WHERE e.course_id = ? AND e.removed_at IS NULL
              AND NOT EXISTS (SELECT 1 FROM attendance a WHERE a.session_id = ? AND a.student_id = s.id)
           ORDER BY 3""", arrayOf(sessionId.toString(), courseId.toString(), sessionId.toString())
    ).use { c ->
        c.map {
            SessionMark(Student(it.getLong(0), it.getString(1), it.getString(2)),
                if (it.isNull(3)) null else it.getString(3), if (it.isNull(4)) null else it.getString(4),
                if (it.isNull(5)) null else it.getLong(5), if (it.isNull(6)) null else it.getString(6))
        }
    }

    /** Full attendance as CSV: one row per student, one column per session, then the percentage. */
    fun courseCsv(courseId: Long): String {
        val sessions = sessions(courseId).sortedBy { it.startedAt }
        val roster = roster(courseId)
        val marks = HashMap<Pair<Long, Long>, String>()
        readableDatabase.rawQuery(
            """SELECT a.session_id, a.student_id, a.status, a.method FROM attendance a
               JOIN session s ON s.id = a.session_id WHERE s.course_id = ?""", arrayOf(courseId.toString())
        ).use { c ->
            while (c.moveToNext()) {
                val method = c.getString(3)
                val code = when (c.getString(2)) {
                    "present" -> if (method == "leave") "G" else "P"
                    "late" -> "L"
                    "excused" -> "E"
                    else -> "A"
                }
                marks[c.getLong(0) to c.getLong(1)] = if (method == "manual") "$code*" else code
            }
        }
        val fmt = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.US)
        val sb = StringBuilder()
        sb.append(att.core.Csv.row("college_id", "name", *sessions.map { fmt.format(java.util.Date(it.startedAt)) }.toTypedArray(), "attended_pct"))
            .append('\n')
        for (r in roster) {
            val cells = sessions.map { marks[it.id to r.student.id] ?: "" }
            val held = cells.count { it.isNotEmpty() && !it.startsWith("E") }
            val attended = cells.count { it.startsWith("P") || it.startsWith("L") || it.startsWith("G") }
            val pct = if (held == 0) "" else String.format(java.util.Locale.US, "%.0f", 100.0 * attended / held)
            sb.append(att.core.Csv.row(r.student.collegeId, r.student.name, *cells.toTypedArray(), pct)).append('\n')
        }
        sb.append("# P present, L late, A absent, E excused (leave, not counted), G attendance granted (leave), * marked by hand\n")
        return sb.toString()
    }

    // ---- leave requests (LV-1 to LV-14) ----

    /** Beacon secret and signing key of the student's active phone, or null. */
    fun activePhone(studentId: Long): Pair<ByteArray, ByteArray>? = readableDatabase.rawQuery(
        """SELECT beacon_secret, sign_pub FROM registration WHERE student_id = ? AND approved = 1 AND revoked_at IS NULL
           ORDER BY id DESC LIMIT 1""", arrayOf(studentId.toString())
    ).use { if (it.moveToFirst()) it.getBlob(0) to it.getBlob(1) else null }

    fun student(id: Long): Student? = readableDatabase.rawQuery(
        "SELECT id, college_id, name FROM student WHERE id = ?", arrayOf(id.toString())
    ).use { c -> c.map { Student(it.getLong(0), it.getString(1), it.getString(2)) }.firstOrNull() }

    /** Saves a request; a repeat of the same request is ignored. Returns true if it was new. */
    fun addLeave(studentId: Long, r: att.core.LeaveRequest, byTeacher: Boolean = false): Boolean {
        val id = writableDatabase.insertWithOnConflict("leave_request", null, ContentValues().apply {
            put("request_id", r.requestId); put("student_id", studentId); put("leave_type", r.type)
            put("from_day", r.fromDay); put("to_day", r.toDay); put("session_tag", r.sessionTag)
            put("course_name", r.courseName); put("reason", r.reason)
            if (r.photo.isNotEmpty()) put("certificate", r.photo)
            put("received_at", System.currentTimeMillis()); put("by_teacher", if (byTeacher) 1 else 0)
        }, SQLiteDatabase.CONFLICT_IGNORE)
        if (id != -1L) audit("leave_received", "student=$studentId request=${r.requestId} type=${r.type} by_teacher=$byTeacher")
        return id != -1L
    }

    private val leaveSelect = """SELECT l.id, l.request_id, s.id, s.college_id, s.name, l.leave_type, l.from_day, l.to_day,
        l.session_tag, l.course_name, l.reason, l.certificate IS NOT NULL, l.received_at, l.decision, l.counts_as,
        l.comment, l.by_teacher FROM leave_request l JOIN student s ON s.id = l.student_id"""

    private fun leaveOf(it: Cursor) = LeaveRow(it.getLong(0), it.getLong(1), Student(it.getLong(2), it.getString(3), it.getString(4)),
        it.getString(5), it.getInt(6), it.getInt(7), it.getInt(8), it.getString(9), it.getString(10), it.getInt(11) == 1,
        it.getLong(12), it.getInt(13), it.getInt(14), it.getString(15), it.getInt(16) == 1)

    fun leaves(onlyPending: Boolean): List<LeaveRow> = readableDatabase.rawQuery(
        leaveSelect + (if (onlyPending) " WHERE l.decision IN (0, 3)" else "") + " ORDER BY l.received_at DESC", null
    ).use { c -> c.map { leaveOf(it) } }

    fun leave(id: Long): LeaveRow? = readableDatabase.rawQuery("$leaveSelect WHERE l.id = ?", arrayOf(id.toString()))
        .use { c -> c.map { leaveOf(it) }.firstOrNull() }

    fun leavePhoto(id: Long): ByteArray? = readableDatabase.rawQuery(
        "SELECT certificate FROM leave_request WHERE id = ?", arrayOf(id.toString())
    ).use { if (it.moveToFirst() && !it.isNull(0)) it.getBlob(0) else null }

    /** Decisions the student's phone should learn about (LV-10). */
    fun decisionsFor(studentId: Long): List<att.core.LeaveDecision> = readableDatabase.rawQuery(
        """SELECT request_id, decision, counts_as, comment FROM leave_request
           WHERE student_id = ? AND by_teacher = 0 ORDER BY received_at DESC LIMIT 100""", arrayOf(studentId.toString())
    ).use { c -> c.map { att.core.LeaveDecision(it.getLong(0), it.getInt(1), it.getInt(2), it.getString(3)) } }

    /** Sessions in [courseId] where the student was granted attendance through leave (LV-8). */
    fun grantedCount(courseId: Long, studentId: Long): Int = readableDatabase.rawQuery(
        """SELECT COUNT(*) FROM attendance a JOIN session s ON s.id = a.session_id
           WHERE s.course_id = ? AND a.student_id = ? AND a.method = 'leave' AND a.status = 'present'""",
        arrayOf(courseId.toString(), studentId.toString())
    ).use { it.moveToFirst(); it.getInt(0) }

    fun decide(id: Long, decision: Int, countsAs: Int, comment: String) {
        writableDatabase.update("leave_request", ContentValues().apply {
            put("decision", decision); put("counts_as", countsAs); put("comment", comment)
            put("decided_at", System.currentTimeMillis())
        }, "id = ?", arrayOf(id.toString()))
        audit("leave_decided", "leave=$id decision=$decision counts_as=$countsAs")
        leave(id)?.let { applyLeave(it) }
    }

    /** The sessions an approved request covers, and the courses they belong to. */
    fun coveredSessions(l: LeaveRow): List<Pair<Long, Long>> {
        if (l.sessionTag != 0) {
            return readableDatabase.rawQuery("SELECT id, course_id FROM session WHERE tag = ?", arrayOf(l.sessionTag.toString()))
                .use { c -> c.map { it.getLong(0) to it.getLong(1) } }
        }
        val zone = java.time.ZoneId.systemDefault()
        val rows = readableDatabase.rawQuery(
            """SELECT s.id, s.course_id, s.started_at, c.name FROM session s
               JOIN enrollment e ON e.course_id = s.course_id AND e.student_id = ?
               JOIN course c ON c.id = s.course_id""", arrayOf(l.student.id.toString())
        ).use { c -> c.map { listOf(it.getLong(0), it.getLong(1), it.getLong(2), it.getString(3)) } }
        val named = l.courseName.isNotBlank() && rows.any { it[3] == l.courseName }
        return rows.filter {
            val day = java.time.Instant.ofEpochMilli(it[2] as Long).atZone(zone).toLocalDate().toEpochDay()
            day in l.fromDay..l.toDay && (!named || it[3] == l.courseName)
        }.map { (it[0] as Long) to (it[1] as Long) }
    }

    /**
     * Writes an approved request into attendance: excused (left out of the percentage) or
     * attendance granted (counted present). A beacon check-in on a covered day is kept, except
     * for a request made during that session (leaving early, LV-9).
     */
    fun applyLeave(l: LeaveRow) {
        if (l.decision != att.core.LeaveDecision.APPROVED) return
        val status = if (l.countsAs == att.core.LeaveDecision.GRANTED) "present" else "excused"
        val db = writableDatabase
        for ((sessionId, _) in coveredSessions(l)) {
            val existing = db.rawQuery("SELECT status, method FROM attendance WHERE session_id = ? AND student_id = ?",
                arrayOf(sessionId.toString(), l.student.id.toString())).use { if (it.moveToFirst()) it.getString(0) to it.getString(1) else null }
            if (l.sessionTag == 0 && existing != null && existing.second == "beacon") continue
            if (existing != null && existing.second == "leave" && existing.first == status) continue
            db.insertWithOnConflict("attendance", null, ContentValues().apply {
                put("session_id", sessionId); put("student_id", l.student.id); put("status", status)
                put("method", "leave"); put("reason", (if (l.sessionTag != 0) "left early: " else "leave: ") + l.type)
            }, SQLiteDatabase.CONFLICT_REPLACE)
        }
    }

    // ---- audit log with hash chain (DAT-6, MIT-13) ----

    fun audit(action: String, detail: String) {
        val db = writableDatabase
        val prev = db.rawQuery("SELECT hash FROM audit ORDER BY id DESC LIMIT 1", null)
            .use { if (it.moveToFirst()) it.getBlob(0) else ByteArray(32) }
        val at = System.currentTimeMillis()
        val hash = Ascon.hash256(prev + ByteBuffer.allocate(8).putLong(at).array() + action.toByteArray() + byteArrayOf(0) + detail.toByteArray())
        db.insert("audit", null, ContentValues().apply {
            put("at", at); put("action", action); put("detail", detail); put("prev_hash", prev); put("hash", hash)
        })
    }

    /** Recomputes the chain; returns the id of the first broken entry, or null if intact (DB-4). */
    fun verifyAudit(): Long? {
        var prev = ByteArray(32)
        readableDatabase.rawQuery("SELECT id, at, action, detail, prev_hash, hash FROM audit ORDER BY id", null).use { c ->
            while (c.moveToNext()) {
                val expect = Ascon.hash256(prev + ByteBuffer.allocate(8).putLong(c.getLong(1)).array() +
                    c.getString(2).toByteArray() + byteArrayOf(0) + c.getString(3).toByteArray())
                if (!c.getBlob(4).contentEquals(prev) || !c.getBlob(5).contentEquals(expect)) return c.getLong(0)
                prev = c.getBlob(5)
            }
        }
        return null
    }
}

private inline fun <T> Cursor.map(f: (Cursor) -> T): List<T> {
    val out = ArrayList<T>(count)
    while (moveToNext()) out += f(this)
    return out
}
