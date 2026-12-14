package com.focusguardpro.app

import android.app.Application
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.focusguardpro.app.db.AppDatabase
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class RoomMigrationIntegrityTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        AppDatabase.closeDatabase()
        context.deleteDatabase("focusguard_fitness_db")
    }

    @After
    fun tearDown() {
        AppDatabase.closeDatabase()
        context.deleteDatabase("focusguard_fitness_db")
    }

    @Test
    fun loadExpectedRoomMigrations_resolvesAllSixContinuousMigrations1To7() {
        val migrations = FocusGuardApp.loadExpectedRoomMigrations()
        assertEquals(6, migrations.size)
        for (i in 0 until 6) {
            assertEquals(i + 1, migrations[i].startVersion)
            assertEquals(i + 2, migrations[i].endVersion)
        }
    }

    @Test
    fun upgradeFromVersion6ToVersion7_preservesExistingDiaryAndSystemStateWithoutDestructiveWipe() {
        // Seed a real SQLite v6 database matching AppDatabase schema prior to MIGRATION_6_7
        val dbFile = context.getDatabasePath("focusguard_fitness_db")
        dbFile.parentFile?.mkdirs()
        val sqlite = SQLiteDatabase.openOrCreateDatabase(dbFile, null)
        try {
            sqlite.execSQL(
                "CREATE TABLE IF NOT EXISTS `exercise_logs` (" +
                    "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                    "`timestamp` INTEGER NOT NULL, " +
                    "`exerciseType` TEXT NOT NULL, " +
                    "`reps` INTEGER NOT NULL, " +
                    "`durationSeconds` INTEGER NOT NULL, " +
                    "`notes` TEXT NOT NULL)"
            )
            sqlite.execSQL(
                "CREATE TABLE IF NOT EXISTS `system_state` (" +
                    "`stateKey` TEXT NOT NULL, " +
                    "`stateValue` TEXT NOT NULL, " +
                    "`lastUpdated` INTEGER NOT NULL, " +
                    "PRIMARY KEY(`stateKey`))"
            )
            sqlite.execSQL(
                "CREATE TABLE IF NOT EXISTS `audit_records` (" +
                    "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                    "`eventType` TEXT NOT NULL, " +
                    "`timestamp` INTEGER NOT NULL, " +
                    "`details` TEXT NOT NULL, " +
                    "`durationMillis` INTEGER NOT NULL DEFAULT 0)"
            )
            sqlite.execSQL(
                "CREATE TABLE IF NOT EXISTS `daily_usage_snapshots` (" +
                    "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                    "`dayKey` TEXT NOT NULL, " +
                    "`packageName` TEXT NOT NULL, " +
                    "`minutes` INTEGER NOT NULL)"
            )
            sqlite.execSQL(
                "CREATE UNIQUE INDEX IF NOT EXISTS `index_daily_usage_snapshots_dayKey_packageName` " +
                    "ON `daily_usage_snapshots` (`dayKey`, `packageName`)"
            )
            sqlite.execSQL(
                "CREATE TABLE IF NOT EXISTS `diary_entries` (" +
                    "`dateKey` TEXT NOT NULL, " +
                    "`note` TEXT NOT NULL, " +
                    "`isHoliday` INTEGER NOT NULL, " +
                    "`lastUpdated` INTEGER NOT NULL, " +
                    "PRIMARY KEY(`dateKey`))"
            )
            sqlite.execSQL(
                "INSERT INTO `diary_entries` (`dateKey`, `note`, `isHoliday`, `lastUpdated`) " +
                    "VALUES ('20260401', 'Preserved journal entry across v6->v7 upgrade', 1, 1775000000000)"
            )
            sqlite.execSQL(
                "INSERT INTO `system_state` (`stateKey`, `stateValue`, `lastUpdated`) " +
                    "VALUES ('STEP_GOAL', '8000', 1775000000000)"
            )
            sqlite.version = 6
        } finally {
            sqlite.close()
        }

        // Open Room via hardened FocusGuardApp initializer (NO fallbackToDestructiveMigration!)
        FocusGuardApp.ensureRoomMainThreadQueries(context)
        val dao = AppDatabase.getDatabase(context).systemDao()

        val diary = dao.getDiaryEntry("20260401")
        assertNotNull("Diary entry must survive v6->v7 migration intact", diary)
        assertEquals("Preserved journal entry across v6->v7 upgrade", diary!!.note)
        assertTrue(diary.isHoliday)
        assertEquals("8000", dao.getState("STEP_GOAL"))

        // Verify v7 todo_items table was created by MIGRATION_6_7 and is writable
        val task = DisciplineDataRepository.createTask(context, "20260402", "Post-migration task")
        assertTrue(task.item.id > 0L)
        assertEquals(1, dao.getTodosForDate("20260402").size)
    }

    @Test
    fun journalSave_replacesSameDateKeyWithoutDuplicatesAndPreservesHolidayFlag() {
        FocusGuardApp.ensureRoomMainThreadQueries(context)
        val dao = AppDatabase.getDatabase(context).systemDao()

        // Mark date as holiday first
        DisciplineDataRepository.saveJournalEntry(context, "20260410", "Morning draft", "Focused", 4, listOf("Deep Work"))
        val initial = dao.getDiaryEntry("20260410")!!
        dao.upsertDiaryEntry(initial.copy(isHoliday = true))

        // Save updated note for the exact same dateKey
        val saved = DisciplineDataRepository.saveJournalEntry(
            context, "20260410", "Final evening reflection", "Calm", 5, listOf("Deep Work", "Gratitude")
        )
        assertEquals("20260410", saved.dateKey)
        assertEquals("Final evening reflection", saved.note)
        assertTrue("Holiday flag must be preserved when updating journal text", saved.isHoliday)

        val entries = dao.getDiaryEntriesBetween("20260410", "20260410")
        assertEquals("Only one logical row per dateKey must exist", 1, entries.size)
        assertEquals("Final evening reflection", entries[0].note)
    }
}
