package dev.gist.checkin

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.text.InputType
import android.widget.EditText

/**
 * Adds a one-off time [minutes] from now to check-in [id] in [context]'s profile ([QuickTime],
 * in the core) and sets its alarm. Returns the time, or null if it already rings then (or the
 * check-in is gone).
 */
fun QuickTime.add(context: Context, id: String, minutes: Int): AlarmTime? {
    val (c, t) = add(Store(context), id, minutes) ?: return null
    AlarmScheduler.schedule(context, c)
    return t
}

/** Asks for a number of minutes (1 to a day), then [onPick]. */
fun QuickTime.askOther(activity: Activity, onPick: (Int) -> Unit) {
    val field = EditText(activity).apply {
        hint = "Minutes"
        tag = "quick-other-minutes"
        inputType = InputType.TYPE_CLASS_NUMBER
        isSingleLine = true
    }
    AlertDialog.Builder(activity)
        .setTitle("In how many minutes?")
        .setView(activity.column().apply { setPadding(activity.dp(24), activity.dp(8), activity.dp(24), activity.dp(8)); add(field) })
        .setPositiveButton("Set") { _, _ ->
            val m = field.text.toString().toIntOrNull()
            if (m == null || m < 1 || m > MAX) {
                android.widget.Toast.makeText(activity, "Between 1 and $MAX minutes.", android.widget.Toast.LENGTH_SHORT).show()
            } else onPick(m)
        }
        .setNegativeButton("Cancel", null)
        .show()
}
