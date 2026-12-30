package com.chronos.ai

import android.content.Context
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.chronos.ai.data.local.ChronosDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

/** Runs the same fixture on native SQLite under Robolectric and on Android.
 * The database name is unique per run and never refers to the user's database. */
abstract class SchoolMigrationChecks {
    @Test fun v3PreservesTasksAndAddsLearningTables() = upgrade(3)
    @Test fun experimentalV4KeepsTheOriginalSchoolRecords() = upgrade(4, earlyExperiment = true)
    @Test fun v4WithLearningTablesKeepsExistingUnits() = upgrade(4)
    @Test fun v5PreservesProgressAndDraftSurvivesCloseReopen() = upgrade(5)
    @Test fun v6PreservesMemoryAndAddsOnlyDraftFields() = upgrade(6)

    private fun upgrade(version: Int, earlyExperiment: Boolean = false) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "chronos-test-${UUID.randomUUID()}.db"
        val hasUnits = version >= 4 && !earlyExperiment
        val callback = object : SupportSQLiteOpenHelper.Callback(version) {
            override fun onCreate(db: SupportSQLiteDatabase) {
                db.execSQL("""CREATE TABLE courses (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, courseName TEXT NOT NULL,
                    dayOfWeek INTEGER NOT NULL, startTime TEXT NOT NULL, endTime TEXT NOT NULL, location TEXT NOT NULL,
                    startWeek INTEGER NOT NULL, endWeek INTEGER NOT NULL, weekType INTEGER NOT NULL)""")
                db.execSQL("""CREATE TABLE tasks (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, title TEXT NOT NULL,
                    description TEXT NOT NULL, taskType TEXT NOT NULL, scheduledDate TEXT NOT NULL, scheduledTime TEXT,
                    deadline INTEGER, status TEXT NOT NULL, priority TEXT NOT NULL, alarmTime INTEGER,
                    isStrongAlarm INTEGER NOT NULL, projectGroup TEXT, createdAt INTEGER NOT NULL, updatedAt INTEGER NOT NULL,
                    durationMinutes INTEGER, priorityLocked INTEGER NOT NULL DEFAULT 0, planWork TEXT)""")
                db.execSQL("""CREATE TABLE chat_messages (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, role TEXT NOT NULL,
                    content TEXT, toolCallsJson TEXT, toolCallId TEXT, toolName TEXT, cardType TEXT NOT NULL,
                    cardPayloadJson TEXT, timestamp INTEGER NOT NULL)""")
                db.execSQL("INSERT INTO tasks VALUES(9,'保留的待办','','ONE_OFF','2026-12-01',NULL,NULL,'TODO','NORMAL',NULL,0,NULL,1,1,30,1,NULL)")
                db.execSQL("INSERT INTO courses VALUES(1,'数学',2,'08:00','08:45','教室',1,16,0)")
                if (earlyExperiment) {
                    db.execSQL("CREATE TABLE school_records (title TEXT)")
                    db.execSQL("INSERT INTO school_records VALUES('v4-test')")
                }
                if (!hasUnits) return
                ChronosDatabase.MIGRATION_3_4.migrate(db)
                db.execSQL("INSERT INTO learning_goals VALUES('g','旧目标','能应用','',NULL,4,'ACTIVE','{}','{}','UNVERIFIED','',30,'ON_TRACK',1,10,10)")
                db.execSQL("INSERT INTO learning_units VALUES('u','g',1,'旧课程','目标','标准','[]','项',5,30,'{}','IN_PROGRESS',2,1,82,3,'2026-12-31','2026-12-29','保留反馈',10)")
                db.execSQL("INSERT INTO learning_day_items VALUES('i','g','u','2026-12-29',NULL,20,'五项',5,'NEW','IN_PROGRESS','保留进度','',10,10)")
                db.execSQL("INSERT INTO learning_materials VALUES('m','g','教材','UPLOAD','raw','text','','',0,'text/plain','test',3,1,'INDEXED',NULL,10,'')")
                if (version >= 5) {
                    ChronosDatabase.MIGRATION_4_5.migrate(db)
                    db.execSQL("UPDATE learning_day_items SET completedCount=2, reviewedAt=10")
                }
                if (version >= 6) {
                    ChronosDatabase.MIGRATION_5_6.migrate(db)
                    db.execSQL("UPDATE learning_units SET stabilityDays=9.5, difficulty=4.0, reviewCount=2, lastReviewDate='2026-12-29'")
                }
            }
            override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = error("test setup must create a fresh database")
        }
        val config = SupportSQLiteOpenHelper.Configuration.builder(context).name(name).callback(callback).build()
        try {
            FrameworkSQLiteOpenHelperFactory().create(config).use { assertEquals(version, it.writableDatabase.version) }
            runBlocking(Dispatchers.IO) {
                val db = ChronosDatabase.open(context, name)
                try {
                    val sql = db.openHelper.writableDatabase
                    assertEquals(7, sql.version)
                    sql.query("PRAGMA foreign_key_check").use { assertEquals(0, it.count) }
                    sql.query("PRAGMA quick_check").use { assertTrue(it.moveToFirst()); assertEquals("ok", it.getString(0)) }
                    assertEquals("保留的待办", db.taskDao().getAllTasks().single().title)
                    assertEquals("数学", db.courseDao().getAllCourses().single().courseName)
                    if (earlyExperiment) sql.query("SELECT title FROM school_records").use {
                        assertTrue(it.moveToFirst()); assertEquals("v4-test", it.getString(0))
                    }
                    val dao = db.learningDao()
                    if (!hasUnits) { assertTrue(dao.allUnits().isEmpty()); return@runBlocking }
                    val unit = dao.allUnits().single()
                    assertEquals(2, unit.attempts)
                    assertEquals(82, unit.masteryScore)
                    assertEquals("保留反馈", unit.lastFeedback)
                    assertEquals("2026-12-31", unit.nextReviewDate)
                    assertEquals(3, unit.intervalDays)
                    assertEquals(if (version == 6) 9.5 else null, unit.stabilityDays)
                    assertEquals(if (version == 6) 2 else 0, unit.reviewCount)
                    assertEquals("UNASSESSED", dao.allMaterials().single().evidenceState)
                    assertEquals(if (version >= 5) 2 else null, dao.getDayItem("i")?.completedCount)
                    assertEquals("", unit.draftRecall)
                    assertEquals(1, dao.saveAnswerDraft("u", 2, "{}", "重开后仍在", "第二题"))
                } finally { db.close() }
                val reopened = ChronosDatabase.open(context, name)
                try {
                    val unit = reopened.learningDao().allUnits().single()
                    assertEquals("重开后仍在", unit.draftRecall)
                    assertEquals("第二题", unit.draftTransfer)
                } finally { reopened.close() }
            }
        } finally { context.deleteDatabase(name) }
    }
}
