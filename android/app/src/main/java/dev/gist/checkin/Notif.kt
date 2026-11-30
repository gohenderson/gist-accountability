package dev.gist.checkin

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build

object Notif {
    private const val CH_ALARM = "checkin_alarm"
    private const val CH_WAITING = "checkin_waiting"
    private const val CH_QUIET = "checkin_quiet"
    private const val CH_SETUP = "setup"
    private const val CH_COMMENTS = "comments"
    const val ID_PERMISSION = 3
    const val ID_ALARM = 1
    private const val ID_WAITING = 2

    fun ensureChannels(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CH_ALARM, "Check-in alarm", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "The ringing check-in alarm"
                setSound(null, null)      // the service plays the sound itself
                enableVibration(false)    // ...and vibrates itself
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_WAITING, "Check-in reminders", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Shown when a check-in is still unanswered"
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
        )
    }

    private fun surveyIntent(context: Context): PendingIntent =
        PendingIntent.getActivity(
            context, 10, CheckinActivity.alarmIntent(context),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

    /**
     * The waiting check-in, if it's a soft alarm: its notifications get Snooze and Dismiss
     * buttons. Strict alarms get none (only their steps stop them).
     */
    private fun softPending(context: Context): Pending? {
        val store = Store(alarmContext(context))
        return store.alarmPending.firstOrNull()?.takeIf { store.isSoft(it) }
    }

    /**
     * The profile whose alarm the alarm screen shows: [context]'s if it has one waiting, else
     * the one you're on, else any (every profile's alarms ring, whichever you're on).
     */
    private fun alarmContext(context: Context): Context =
        Profiles.withAlarm(context, Profiles.explicit(context))?.let { Profiles.scoped(context, it) } ?: context

    /** The waiting alarm's title: its name, and its profile's when you have several. */
    private fun alarmTitle(context: Context, fallback: String): String {
        val ctx = alarmContext(context)
        val store = Store(ctx)
        val name = store.alarmPending.firstOrNull()?.let { store.checkin(it.checkinId)?.name } ?: fallback
        return if (Profiles.several(ctx)) "${Profiles.name(ctx, Profiles.of(ctx))} · $name" else name
    }

    /** [codes]: request codes for Snooze and Dismiss (and +1); each notification needs its own. */
    private fun Notification.Builder.softActions(context: Context, p: Pending?, codes: Int = 20): Notification.Builder {
        if (p == null) return this
        val c = Store(context).checkin(p.checkinId) ?: return this
        fun action(label: String, action: String, code: Int): Notification.Action {
            val pi = PendingIntent.getBroadcast(
                context, code, SoftAlarmReceiver.intent(context, action, p),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            return Notification.Action.Builder(null as android.graphics.drawable.Icon?, label, pi).build()
        }
        addAction(action("Snooze ${c.snoozeMinutes} min", SoftAlarmReceiver.ACTION_SNOOZE, codes))
        addAction(action("Dismiss", SoftAlarmReceiver.ACTION_DISMISS, codes + 1))
        return this
    }

    fun alarm(context: Context): Notification {
        ensureChannels(context)
        val pi = surveyIntent(context)
        val soft = softPending(context)
        val b = Notification.Builder(context, CH_ALARM)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(alarmTitle(context, "Daily check-in"))
            .setContentText(if (soft != null) "Snooze, dismiss, or tap to check in." else "Answer the questions to silence the alarm.")
            .softActions(alarmContext(context), soft)
            .setCategory(Notification.CATEGORY_ALARM)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setContentIntent(pi)
            .setFullScreenIntent(pi, true)
        if (Build.VERSION.SDK_INT >= 31) {
            b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        }
        return b.build()
    }

    fun showWaiting(context: Context) {
        // Pointless (and in the way) while the alarm screen itself is open.
        if (CheckinActivity.visible) return
        ensureChannels(context)
        val pi = surveyIntent(context)
        val n = Notification.Builder(context, CH_WAITING)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Check-in still waiting")
            .setContentText(if (Profiles.several(context)) "${alarmTitle(context, "Check-in")}: tap to answer it." else "Tap to answer your check-in.")
            .softActions(alarmContext(context), softPending(context))
            .setCategory(Notification.CATEGORY_REMINDER)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setContentIntent(pi)
            .setFullScreenIntent(pi, true)
            .build()
        context.getSystemService(NotificationManager::class.java).notify(ID_WAITING, n)
    }

    /**
     * Android 14+ can turn off "Full-screen notifications" for apps installed outside Google
     * Play when they're updated. Without it, alarms can't take over the lock screen, so say so
     * right away and link straight to the switch.
     */
    fun showFullScreenPermissionLost(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CH_SETUP, "Setup problems", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "When a permission alarms need gets turned off"
            }
        )
        val pi = PendingIntent.getActivity(context, 11, fixFullScreenIntent(context),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = Notification.Builder(context, CH_SETUP)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Turn full-screen alarms back on")
            .setContentText("Android switched it off (this can happen after an update). Tap to fix.")
            .setStyle(Notification.BigTextStyle().bigText(
                "Android switched off Gist's full-screen notification permission, which can happen after " +
                    "an update. Until it's back on, alarms can't appear over the lock screen. Tap to turn it on."
            ))
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        nm.notify(ID_PERMISSION, n)
    }

    /**
     * Where tapping "Turn full-screen alarms back on" goes: straight to the system setting,
     * named explicitly (the Settings app's own screen for it, looked up here) so no other app
     * can answer the notification's intent. If the phone has no such screen, Gist's start
     * page, whose setup card has the same button.
     */
    private fun fixFullScreenIntent(context: Context): android.content.Intent {
        val settings = android.content.Intent(
            android.provider.Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT,
            android.net.Uri.parse("package:${context.packageName}")
        )
        val target = settings.resolveActivity(context.packageManager)
        return if (target != null) settings.setComponent(target)
        else android.content.Intent(context, MainActivity::class.java)
    }

    /**
     * A "no alarm" check-in (Checkin.QUIET) came due: a silent notification, one per check-in.
     * Tap to do it; a soft one also gets Snooze and Dismiss. Swiping it away leaves it waiting.
     */
    fun showQuiet(context: Context, p: Pending) {
        val c = Store(context).checkin(p.checkinId) ?: return
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CH_QUIET, "Reminders (no alarm)", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Check-ins and tasks set to No alarm: no sound, no vibration"
                setSound(null, null)
                enableVibration(false)
            }
        )
        val open = CheckinActivity.editIntent(context, p.checkinId, p.day, p.time).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val title = if (Profiles.several(context)) "${c.name} · ${Profiles.name(context, Profiles.of(context))}" else c.name
        val pi = PendingIntent.getActivity(
            context, quietId(context, c.id), open,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val n = Notification.Builder(context, CH_QUIET)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(if (c.soft) "Tap to do it, or snooze or dismiss." else "Tap to do it.")
            .softActions(context, p.takeIf { c.soft }, codes = quietId(context, c.id) * 2)
            .setCategory(Notification.CATEGORY_REMINDER)
            .setOnlyAlertOnce(true)
            .setContentIntent(pi)
            .build()
        nm.notify(quietId(context, c.id), n)
    }

    fun clearQuiet(context: Context, checkinId: String) {
        context.getSystemService(NotificationManager::class.java).cancel(quietId(context, checkinId))
    }

    private fun quietId(context: Context, checkinId: String) = 1000 + (Profiles.hash(context, checkinId) and 0xffff)

    /**
     * Someone's new comments ([news], just synced in): one notification per thing they're on,
     * the latest comment's words. Tap to open its comments.
     */
    fun showComments(context: Context, news: List<Comment>) {
        if (news.isEmpty()) return
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CH_COMMENTS, "Comments", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "New comments on your check-ins, tasks and notes, and on what's shared with you"
            }
        )
        val comments = Comments(context)
        for ((thread, list) in news.groupBy { it.thread }) {
            val last = list.maxBy { it.at }
            val on = comments.titleOf(thread) ?: "a check-in"
            val who = last.authorName.ifBlank { "Someone" }
            val title = (if (list.size > 1) "${list.size} comments on $on" else "$who on $on") +
                if (Profiles.several(context)) " · ${Profiles.name(context, Profiles.of(context))}" else ""
            val id = commentsId(context, thread)
            val open = CommentsActivity.intent(context, thread, on).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val pi = PendingIntent.getActivity(context, id, Profiles.distinct(open, context, "comments/$thread"),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val text = if (list.size > 1) "$who: ${last.text}" else last.text
            val n = Notification.Builder(context, CH_COMMENTS)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(Notification.BigTextStyle().bigText(text))
                .setCategory(Notification.CATEGORY_MESSAGE)
                .setContentIntent(pi)
                .setAutoCancel(true)
                .build()
            nm.notify(id, n)
        }
    }

    /** You've opened [thread]'s comments: its notification goes. */
    fun clearComments(context: Context, thread: String) {
        context.getSystemService(NotificationManager::class.java).cancel(commentsId(context, thread))
    }

    private fun commentsId(context: Context, thread: String) = 0x20000 + (Profiles.hash(context, "comments/$thread") and 0xffff)

    fun clearWaiting(context: Context) {
        context.getSystemService(NotificationManager::class.java).cancel(ID_WAITING)
    }
}
