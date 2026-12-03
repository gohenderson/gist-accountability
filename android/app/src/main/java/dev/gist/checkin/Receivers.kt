package dev.gist.checkin

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build

/** Fired by AlarmManager at a check-in's time (or right after arriving at / leaving its place). */
class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(app: Context, intent: Intent) {
        AlarmTiming.received()
        val context = Profiles.fromIntent(app, intent) // the profile this alarm is for
        val store = Store(context)
        val ringing = Ringing(store)
        val id = intent.getStringExtra(AlarmScheduler.EXTRA_CHECKIN) ?: return
        val c = store.checkin(id) ?: return // deleted since it was scheduled
        val time = ringing.timeOf(c, intent.getStringExtra(AlarmScheduler.EXTRA_TIME))
        val day = ringing.dayOf(c, intent.getStringExtra(AlarmScheduler.EXTRA_DAY))
        val test = intent.getBooleanExtra(AlarmScheduler.EXTRA_TEST, false)
        val placeEvent = intent.getBooleanExtra(EXTRA_PLACE, false)
        // A snoozed ring already passed its place check when it first rang.
        val fromPlace = placeEvent || intent.getBooleanExtra(AlarmScheduler.EXTRA_SNOOZE, false)
        when (val fired = ringing.fired(id, day, time, test, fromPlace, placeEvent)) {
            Ringing.Fired.Gone -> {}
            // Already done early or skipped: stay quiet and move on to the next ring.
            Ringing.Fired.Closed -> AlarmScheduler.schedule(context, c)
            is Ringing.Fired.Locate -> {
                // "Only when at / away from a place": find out where the phone is first.
                val result: PendingResult? = goAsync() // null when called directly (tests)
                LocationTriggers.locate(context) { loc ->
                    try {
                        val rang = Ringing(Store(context)).placeChecked(id, day, time, fired.due) { place ->
                            loc?.let { LocationTriggers.distanceTo(place, it) }
                        }
                        if (rang != null) ring(context, rang) else AlarmScheduler.schedule(context, c) // not there: no ring
                    } finally {
                        result?.finish()
                    }
                }
            }
            is Ringing.Fired.Rings -> ring(context, fired.rang)
        }
    }

    /** Logged and waiting already: say it, show it quietly, or sound the alarm; then arm the next ring. */
    private fun ring(context: Context, rang: Ringing.Rang) {
        when (rang) {
            is Ringing.Rang.Speak -> VoiceService.play(context, rang.checkin)
            is Ringing.Rang.Silent -> Notif.showQuiet(context, rang.pending)
            is Ringing.Rang.Sound -> try {
                context.startForegroundService(
                    Profiles.tag(Intent(context, AlarmService::class.java).putExtra(AlarmService.EXTRA_CHECKIN, rang.checkin.id), context)
                )
            } catch (e: Exception) {
                // Background start refused (only possible if exact alarms were denied).
                // Fall back to a plain full-screen notification.
                Notif.showWaiting(context)
            }
        }
        AlarmScheduler.schedule(context, rang.checkin) // queue the next ring
    }

    companion object {
        /** Set on the alarm a place event schedules (see LocationTriggers.ringNow). */
        const val EXTRA_PLACE = "fromPlace"
    }
}

/** Re-arms alarms after reboot, app update, or clock/time-zone changes. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        // This receiver is exported (system broadcasts need that): act only on the system
        // events it's registered for, never on arbitrary intents from other apps.
        if (intent.action !in SYSTEM_ACTIONS) return
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            // Android drops place watches on reboot (and may on update): set them up again.
            Profiles.contexts(context).forEach { p -> Store(p).checkins.forEach { LocationTriggers.remove(p, it.id) } }
        }
        Profiles.scheduleAll(context) // every profile's alarms ring, whichever you're on
        if (Build.VERSION.SDK_INT >= 34 &&
            !context.getSystemService(NotificationManager::class.java).canUseFullScreenIntent()
        ) {
            Notif.showFullScreenPermissionLost(context)
        }
        if (Profiles.withAlarm(context) != null) Notif.showWaiting(context)
    }
}

private val SYSTEM_ACTIONS = setOf(
    Intent.ACTION_BOOT_COMPLETED,
    Intent.ACTION_MY_PACKAGE_REPLACED,
    Intent.ACTION_TIME_CHANGED,
    Intent.ACTION_TIMEZONE_CHANGED,
    "android.app.action.SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED",
)
