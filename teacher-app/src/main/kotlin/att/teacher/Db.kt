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

data class Course(val id: Long, val name: String, val lateAfterMin: Int, val rssiLimit: Int)
data class Student(val id: Long, val collegeId: String, val name: String)

/** A student in a course with their phone status. [secret] is set only for an approved, active phone. */
data class RosterEntry(val student: Student, val phone: String?, val approved: Boolean, val pending: Boolean, val secret: ByteArray?)

data class PendingRegistration(
    val id: Long, val student: Student, val phoneModel: String, val heardRoom: Boolean, val phoneChange: Boolean,
)

data class SessionRow(val id: Long, val courseId: Long, val startedAt: Long, val endedAt: Long?, val present: Int, val late: Int, val absent: Int)

/**
 * The teacher phone's database (DAT-1). Phase 1 keeps a subset of the full schema; the
 * student row id doubles as the roster index used in acknowledgement pages (DB-3).
 * Encryption at rest (SQLCipher) comes in Phase 3; until then Android's file-based
 * encryption protects it.
 */
class Db(ctx: Context) : SQLiteOpenHelper(ctx, "attendance.db", null, 1) {

    override fun onCreate(db: SQLiteDatabase) {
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

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {}

    // ---- courses ----

    fun courses(): List<Course> = readableDatabase.rawQuery(
        "SELECT id, name, late_after_min, rssi_limit FROM course ORDER BY name", null
    ).use { c -> c.map { Course(it.getLong(0), it.getString(1), it.getInt(2), it.getInt(3)) } }

    fun course(id: Long): Course? = readableDatabase.rawQuery(
        "SELECT id, name, late_after_min, rssi_limit FROM course WHERE id = ?", arrayOf(id.toString())
    ).use { c -> c.map { Course(it.getLong(0), it.getString(1), it.getInt(2), it.getInt(3)) }.firstOrNull() }

    fun addCourse(name: String): Long {
        val id = writableDatabase.insert("course", null, ContentValues().apply {
            put("name", name); put("created_at", System.currentTimeMillis())
        })
        audit("course_created", "$id $name")
        return id
    }

    fun setCourseSettings(id: Long, lateAfterMin: Int, rssiLimit: Int) {
        writableDatabase.update("course", ContentValues().apply {
            put("late_after_min", lateAfterMin); put("rssi_limit", rssiLimit)
        }, "id = ?", arrayOf(id.toString()))
        audit("course_settings", "$id late=$lateAfterMin rssi=$rssiLimit")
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
        return s
    }

    fun roster(courseId: Long): List<RosterEntry> = readableDatabase.rawQuery(
        """SELECT s.id, s.college_id, s.name,
              (SELECT phone_model FROM registration r WHERE r.student_id = s.id AND r.revoked_at IS NULL ORDER BY r.id DESC LIMIT 1),
              (SELECT approved FROM registration r WHERE r.student_id = s.id AND r.revoked_at IS NULL ORDER BY r.id DESC LIMIT 1),
              (SELECT beacon_secret FROM registration r WHERE r.student_id = s.id AND r.revoked_at IS NULL AND r.approved = 1 ORDER BY r.id DESC LIMIT 1)
           FROM enrollment e JOIN student s ON s.id = e.student_id
           WHERE e.course_id = ? ORDER BY s.name""", arrayOf(courseId.toString())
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
           JOIN enrollment e ON e.student_id = s.id AND e.course_id = ?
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
               SELECT ?, student_id, 'absent', 'none' FROM enrollment WHERE course_id = ?""",
            arrayOf<Any>(sessionId, courseId)
        )
        db.update("session", ContentValues().apply { put("ended_at", System.currentTimeMillis()) }, "id = ?", arrayOf(sessionId.toString()))
        audit("session_ended", "session=$sessionId")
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
                val code = when (c.getString(2)) { "present" -> "P"; "late" -> "L"; else -> "A" }
                marks[c.getLong(0) to c.getLong(1)] = if (c.getString(3) == "manual") "$code*" else code
            }
        }
        val fmt = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.US)
        val sb = StringBuilder()
        sb.append(att.core.Csv.row("college_id", "name", *sessions.map { fmt.format(java.util.Date(it.startedAt)) }.toTypedArray(), "attended_pct"))
            .append('\n')
        for (r in roster) {
            val cells = sessions.map { marks[it.id to r.student.id] ?: "" }
            val held = cells.count { it.isNotEmpty() }
            val attended = cells.count { it.startsWith("P") || it.startsWith("L") }
            val pct = if (held == 0) "" else String.format(java.util.Locale.US, "%.0f", 100.0 * attended / held)
            sb.append(att.core.Csv.row(r.student.collegeId, r.student.name, *cells.toTypedArray(), pct)).append('\n')
        }
        sb.append("# P present, L late, A absent, * marked by hand\n")
        return sb.toString()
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
