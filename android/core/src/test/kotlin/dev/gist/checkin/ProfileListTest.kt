package dev.gist.checkin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Profiles on the JVM: names and order, the one you're on, adding (empty), renaming, removing
 * (not the first, not the current one; nothing of it left) and finding one with an alarm
 * waiting. As the iPhone's ProfilesTests. The emulator's ProfilesTest has their files,
 * alarms and pages.
 */
class ProfileListTest {
    private val db = GistDb(JdbcSql.open())

    @Test
    fun theFirstProfileIsAlwaysThere() {
        assertEquals(listOf(Profile("", "Personal")), ProfileList.all(db))
        assertEquals("", ProfileList.current(db))
        assertFalse(ProfileList.several(db))
        ProfileList.rename(db, "", "  Home ")
        assertEquals("Home", ProfileList.name(db, ""))
        ProfileList.rename(db, "", "   ")
        assertEquals("blank: unchanged", "Home", ProfileList.name(db, ""))
        assertEquals("an unknown one is called the first's default", ProfileList.DEFAULT_NAME, ProfileList.name(db, "nope"))
    }

    @Test
    fun aNewProfileStartsEmptyAndKeepsItsOwnThings() {
        Store(db, "").checkins = listOf(Checkin(id = "home", name = "Home"))
        val work = ProfileList.add(db, " Work ", id = "w1")
        assertEquals(Profile("w1", "Work"), work)
        assertEquals("Profile", ProfileList.add(db, "  ", id = "w2").name)
        assertEquals(listOf("Personal", "Work", "Profile"), ProfileList.all(db).map { it.name })
        assertTrue(ProfileList.several(db))
        assertTrue("starts empty, not with examples", Store(db, "w1").checkins.isEmpty())
        Store(db, "w1").checkins = listOf(Checkin(id = "job", name = "Job"))
        Store(db, "w1").pauseSeconds = Store.PAUSE_CHOICES.last()
        assertEquals(listOf("home"), Store(db, "").checkins.map { it.id })
        assertNotEquals(Store(db, "").pauseSeconds, Store(db, "w1").pauseSeconds)
    }

    @Test
    fun youSwitchOnlyToAProfileThatsThere() {
        ProfileList.add(db, "Work", id = "w1")
        ProfileList.setCurrent(db, "w1")
        assertEquals("w1", ProfileList.current(db))
        ProfileList.setCurrent(db, "gone")
        assertEquals("w1", ProfileList.current(db))
    }

    @Test
    fun removingOneLeavesNothingOfIt() {
        ProfileList.add(db, "Work", id = "w1")
        Store(db, "w1").checkins = listOf(Checkin(id = "job", name = "Job"))
        db.prefs("w1", GistFolder.PREFS).edit().putString("root", "x").commit()
        assertNull("not the first", ProfileList.remove(db, ""))
        ProfileList.setCurrent(db, "w1")
        assertNull("not the one you're on", ProfileList.remove(db, "w1"))
        ProfileList.setCurrent(db, "")
        assertNull("not one that isn't there", ProfileList.remove(db, "gone"))
        assertEquals("its check-ins, to stop their alarms", listOf("job"), ProfileList.remove(db, "w1")!!.map { it.id })
        assertEquals(listOf("Personal"), ProfileList.all(db).map { it.name })
        val left = GistDb.PROFILE_TABLES.sumOf { db.sql.query("SELECT 1 FROM $it WHERE profile_id = ?", "w1").size }
        assertEquals("rows left", 0, left)
    }

    @Test
    fun theAlarmScreenGoesToAProfileWithAnAlarmWaiting() {
        ProfileList.add(db, "Work", id = "w1")
        ProfileList.add(db, "Gym", id = "g1")
        assertNull(ProfileList.withAlarm(db))
        Store(db, "g1").checkins = listOf(Checkin(id = "c", name = "C", enabled = true))
        Store(db, "g1").addPending(Pending("c", "2027-01-15", "07:00"))
        assertEquals("g1", ProfileList.withAlarm(db))
        Store(db, "w1").checkins = listOf(Checkin(id = "d", name = "D", enabled = true))
        Store(db, "w1").addPending(Pending("d", "2027-01-15", "07:00"))
        assertEquals("the one asked for first", "w1", ProfileList.withAlarm(db, first = "w1"))
        ProfileList.setCurrent(db, "g1")
        assertEquals("else the one you're on", "g1", ProfileList.withAlarm(db))
    }
}
