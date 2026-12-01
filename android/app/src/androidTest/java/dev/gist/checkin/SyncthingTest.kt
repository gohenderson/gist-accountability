package dev.gist.checkin

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Gist's Syncthing, in Gist's process (the bridge in libgojni.so): starts, keeps who it is
 * across restarts, has no GUI or REST API, and stops. (Skipped in builds without it; CI's has
 * it.) The bridge's own Go tests check every call, and that nothing listens but the sync port.
 */
@RunWith(AndroidJUnit4::class)
class SyncthingTest {
    private val engine = SyncthingEngine(TestEnv.ctx, File(TestEnv.ctx.cacheDir, "syncthing-test"))

    @Before
    fun setUp() = SyncthingEngine.shared(TestEnv.ctx).stop()

    @After
    fun tearDown() {
        engine.stop()
        engine.home.deleteRecursively()
    }

    @Test
    fun startsWithoutAnApiAndStops() {
        assumeTrue("this build has no Syncthing", engine.available)
        engine.home.deleteRecursively()
        val t0 = System.currentTimeMillis()
        engine.start()
        Log.i("SyncthingTest", "first start (new keys) took ${System.currentTimeMillis() - t0} ms; ${engine.library.length() / 1024} KiB")
        assertTrue(engine.running)
        assertTrue(engine.version(), engine.version().startsWith("v2."))
        val id = engine.deviceId()
        assertTrue(id, id.matches(Regex("[A-Z2-7]{7}(-[A-Z2-7]{7}){7}")))
        assertTrue("no folders until Gist adds them", engine.folderDevices().isEmpty())
        val config = File(engine.home, "config.xml").readText()
        assertTrue("its GUI and REST API are off", Regex("<gui [^>]*enabled=\"false\"").containsMatchIn(config))
        assertTrue("no usage reports", config.contains("<urAccepted>-1</urAccepted>"))
        assertTrue(engine.status().getLong("alloc") > 0)

        // One Syncthing per process: another home isn't started while this one runs.
        val other = SyncthingEngine(TestEnv.ctx, File(TestEnv.ctx.cacheDir, "syncthing-test-2"))
        assertFalse(other.running)
        assertTrue(runCatching { other.start() }.isFailure)

        engine.stop()
        assertFalse(engine.running)

        // Started again, it's the same device (its keys are kept).
        val t1 = System.currentTimeMillis()
        engine.start()
        Log.i("SyncthingTest", "second start took ${System.currentTimeMillis() - t1} ms")
        assertEquals(id, engine.deviceId())
        engine.stop()
        assertFalse(engine.running)
    }
}
