package dev.gist.checkin

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.View
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.scrollTo
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.espresso.matcher.ViewMatchers.withTagValue
import androidx.test.platform.app.InstrumentationRegistry
import org.hamcrest.Matcher
import org.hamcrest.Matchers.equalTo
import org.junit.rules.TestWatcher
import org.junit.runner.Description

/** Shared setup for UI tests. Tests run inside the app's own process, so they can use Store directly. */
object TestEnv {
    val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    val ctx: Context get() = instrumentation.targetContext
    val store: Store get() = Store(ctx)

    fun today(): String = Days.today()

    /**
     * The one result [checkinId] has logged, whatever day it went under. A ring before 4 AM is
     * filed under the previous day, so looking under [today] fails for tests run after midnight.
     */
    fun onlyResult(checkinId: String): SlotResult =
        store.allResults(checkinId, includeSoft = true).values.flatMap { it.values }.single()

    /** Screen on, unlocked, no system dialog in front: otherwise test screens never get focus. */
    fun readyDevice() {
        shell("input keyevent KEYCODE_WAKEUP")
        shell("wm dismiss-keyguard")
        shell("am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS")
        // The notification shade can be left open (unlocking with keys sometimes pulls it
        // down) and then holds the focus, so nothing in the app can be scrolled or tapped.
        // CLOSE_SYSTEM_DIALOGS doesn't always close it; this does.
        shell("cmd statusbar collapse")
    }

    /** Wipe all app state, cancel alarms, stop any ringing, then install the given state. */
    fun reset(
        checkins: List<Checkin>,
        pending: List<Pending> = emptyList(),
        entries: Map<String, Map<String, Boolean>> = emptyMap(),
    ) {
        // Debug builds run the Kotlin and Go cores side by side: any difference fails the test
        // that caused it (most tests reset in their @After).
        val differences = GoCoreLog.differences(ctx)
        if (differences.isNotEmpty()) {
            GoCoreLog.clear(ctx)
            throw AssertionError("The Kotlin and Go cores differ: $differences")
        }
        readyDevice()
        // Only the first profile, and on it (ProfilesTest adds others).
        Profiles.setCurrent(ctx, Profiles.DEFAULT)
        Profiles.all(ctx).filter { it.id != Profiles.DEFAULT }.forEach { Profiles.remove(ctx, it.id) }
        ProfilePicture.remove(ctx, Profiles.DEFAULT)
        Profiles.prefs(ctx, "picture").edit().clear().commit()
        Profiles.prefs(ctx, "comments-seen").edit().clear().commit()
        Profiles.rename(ctx, Profiles.DEFAULT, Profiles.DEFAULT_NAME)
        Store(ctx).checkins.forEach { AlarmScheduler.cancel(ctx, it.id) }
        ctx.stopService(Intent(ctx, AlarmService::class.java))
        // Stopping is asynchronous: wait, or the next test could mistake this alarm for its own.
        eventually(10_000) { if (AlarmService.running) throw AssertionError("alarm service still running") }
        ctx.getSystemService(NotificationManager::class.java).cancelAll()
        Store(ctx).wipe()
        val s = Store(ctx)
        // Home opens on Tasks; most tests are about check-ins, so they start there.
        s.startTab = Store.TAB_CHECKINS
        s.checkins = checkins
        s.pending = pending
        // Answers go to the first check-in at 12:00 (TestEnv.checkin's time).
        checkins.firstOrNull()?.let { c -> entries.forEach { (day, answers) -> s.saveAnswers(day, c.id, "12:00", answers) } }
    }

    /**
     * Writes [values] to the old preferences file [name] (as Gist kept things before the
     * database) and imports it, as an update from that version would.
     */
    fun importLegacy(name: String, values: Map<String, Any>) {
        val e = ctx.getSharedPreferences(name, Context.MODE_PRIVATE).edit()
        values.forEach { (k, v) ->
            when (v) {
                is String -> e.putString(k, v)
                is Int -> e.putInt(k, v)
                is Long -> e.putLong(k, v)
                is Boolean -> e.putBoolean(k, v)
                is Set<*> -> e.putStringSet(k, v.map { it.toString() }.toSet())
                else -> throw IllegalArgumentException(k)
            }
        }
        e.commit()
        Db.get(ctx).importLegacyNow()
    }

    fun checkin(
        id: String,
        name: String = id,
        questions: List<Question> = emptyList(),
        mathCount: Int = 0,
        mathLevel: Int = 1,
        scanCode: String? = null,
        aboutYesterday: Boolean = false,
    ) = Checkin(
        id = id, name = name, times = listOf(AlarmTime(12, 0)), enabled = true,
        aboutYesterday = aboutYesterday,
        steps = steps(questions, mathCount, mathLevel, scanCode),
    )

    /** Math → scan → questions, each only if given, with fixed step ids "m", "s", "q". */
    fun steps(questions: List<Question> = emptyList(), mathCount: Int = 0, mathLevel: Int = 1, scanCode: String? = null) = buildList {
        if (mathCount > 0) add(StepConfig("m", Steps.MATH, mathCount = mathCount, mathLevel = mathLevel))
        if (scanCode != null) add(StepConfig("s", Steps.SCAN, scanCode = scanCode, scanLabel = "Test spot"))
        if (questions.isNotEmpty()) add(StepConfig("q", Steps.QUESTIONS, questions = questions))
    }

    /** Touch down, move in small steps (letting the list relayout), lift. */
    fun dragVertically(x: Int, fromY: Int, toY: Int) {
        val inst = instrumentation
        val start = android.os.SystemClock.uptimeMillis()
        fun send(action: Int, y: Int) {
            val ev = android.view.MotionEvent.obtain(start, android.os.SystemClock.uptimeMillis(), action, x.toFloat(), y.toFloat(), 0)
            inst.sendPointerSync(ev)
            ev.recycle()
        }
        send(android.view.MotionEvent.ACTION_DOWN, fromY)
        val steps = 30
        for (i in 1..steps) {
            send(android.view.MotionEvent.ACTION_MOVE, fromY + (toY - fromY) * i / steps)
            android.os.SystemClock.sleep(30)
        }
        android.os.SystemClock.sleep(200)
        send(android.view.MotionEvent.ACTION_MOVE, toY)
        send(android.view.MotionEvent.ACTION_UP, toY)
        inst.waitForIdleSync()
    }

    /** A view's bounds on screen, found by its tag. */
    fun boundsOf(tag: String): Rect {
        val r = Rect()
        onView(tagged(tag)).check { v, e ->
            if (e != null) throw e
            val xy = IntArray(2)
            v.getLocationOnScreen(xy)
            r.set(xy[0], xy[1], xy[0] + v.width, xy[1] + v.height)
        }
        return r
    }

    private fun kinds() = TestEnv.store.checkin("c")!!.steps.map { it.kind }

    /** Grants or resets "Display over other apps" (what lets an alarm come back to the front). */
    fun allowOverlay(allow: Boolean) {
        shell("appops set ${ctx.packageName} SYSTEM_ALERT_WINDOW ${if (allow) "allow" else "default"}")
    }

    /** Runs a shell command as the `shell` user (can grant permissions, take screenshots…). */
    fun shell(cmd: String): String {
        val pfd = instrumentation.uiAutomation.executeShellCommand(cmd)
        return ParcelFileDescriptor.AutoCloseInputStream(pfd).bufferedReader().use { it.readText() }
    }

    /** Retries [block] until it stops throwing or [timeoutMs] passes (for async UI updates). */
    /**
     * Opens a section card on a check-in's page (CheckinEditActivity.SECTION_*), unless it's
     * already open. They open one at a time; Details is open to start.
     */
    fun openSection(key: String) {
        try {
            onView(tagged("section-chevron:$key")).check(matches(withText("▾")))
        } catch (e: Throwable) {
            onView(tagged("section-header:$key")).perform(scrollTo(), click())
        }
    }

    fun eventually(timeoutMs: Long = 5_000, block: () -> Unit) {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (true) {
            try {
                block()
                return
            } catch (e: Throwable) {
                if (SystemClock.uptimeMillis() > deadline) throw e
                SystemClock.sleep(200)
            }
        }
    }
}

/** Matches the invisible test tags the app puts on a few views (e.g. "q:soda:yes"). */
fun tagged(tag: String): Matcher<View> = withTagValue(equalTo<Any>(tag))

/** Reads a TextView's current text. */
fun textOf(matcher: Matcher<View>): String {
    var text = ""
    onView(matcher).check { view, noView ->
        if (noView != null) throw noView
        text = (view as android.widget.TextView).text.toString()
    }
    return text
}

/** On failure, saves a screenshot to /data/local/tmp/gist-test-failures/ (CI pulls it). */
class FailureScreenshot : TestWatcher() {
    override fun failed(e: Throwable?, description: Description) {
        val name = "${description.testClass.simpleName}-${description.methodName}"
        try {
            TestEnv.shell("mkdir -p /data/local/tmp/gist-test-failures")
            TestEnv.shell("screencap -p /data/local/tmp/gist-test-failures/$name.png")
        } catch (ignored: Exception) {
            // best effort
        }
    }
}
