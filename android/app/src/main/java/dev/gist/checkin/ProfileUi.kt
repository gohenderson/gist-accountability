package dev.gist.checkin

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.text.InputType
import android.widget.EditText

/** Switching, adding, renaming and deleting profiles (the menu and the profile page). */
object ProfileUi {
    /**
     * Opens profile [id]: the start page again, from scratch, in that profile. In the same task
     * (the pages under it close): a new task shows Android's blank starting window in the
     * phone's own theme first, a white flash between two dark profiles.
     */
    @Suppress("DEPRECATION")
    fun switchTo(activity: Activity, id: String) {
        Profiles.setCurrent(activity, id)
        activity.startActivity(Intent(activity, MainActivity::class.java).putExtra(Profiles.EXTRA, id))
        activity.overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out)
        activity.finishAffinity()
    }

    /** "2 waiting", for a profile with check-ins waiting to be answered; else null. */
    fun waitingText(activity: Activity, id: String): String? {
        val n = Store(Profiles.scoped(activity, id)).pending.count { !it.practice }
        return if (n > 0) "$n waiting" else null
    }

    fun add(activity: Activity, then: (Profiles.Profile) -> Unit) {
        val field = nameField(activity, "")
        AlertDialog.Builder(activity)
            .setTitle("New profile")
            .setMessage("A separate setup, say for work: its own check-ins and tasks, settings, Gist folder and devices. It starts empty.")
            .setView(activity.column().apply { setPadding(activity.dp(24), activity.dp(8), activity.dp(24), activity.dp(8)); add(field) })
            .setPositiveButton("Create") { _, _ -> then(Profiles.add(activity, field.text.toString())) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    fun rename(activity: Activity, id: String, then: () -> Unit) {
        val field = nameField(activity, Profiles.name(activity, id))
        AlertDialog.Builder(activity)
            .setTitle("Rename profile")
            .setView(activity.column().apply { setPadding(activity.dp(24), activity.dp(8), activity.dp(24), activity.dp(8)); add(field) })
            .setPositiveButton("Rename") { _, _ ->
                Profiles.rename(activity, id, field.text.toString())
                then()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /**
     * Deletes profile [id] once you say so, then opens your first profile (which can't be
     * deleted). Its check-ins, tasks, answers and settings go from this phone, and its alarms
     * stop; what it synced to its Gist folder stays there.
     */
    fun delete(activity: Activity, id: String) {
        if (id == Profiles.DEFAULT) return
        val name = Profiles.name(activity, id)
        AlertDialog.Builder(activity)
            .setTitle("Delete $name?")
            .setMessage("Its check-ins, tasks, notes, comments, answers and settings are deleted from this phone, and its " +
                "alarms stop. What it synced to its Gist folder stays there.")
            .setPositiveButton("Delete") { _, _ ->
                if (Profiles.current(activity) == id) Profiles.setCurrent(activity, Profiles.DEFAULT)
                Profiles.remove(activity, id)
                switchTo(activity, Profiles.DEFAULT)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun nameField(activity: Activity, text: String) = EditText(activity).apply {
        hint = "e.g. Work"
        setText(text)
        setSelection(text.length)
        tag = "profile-name"
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
        isSingleLine = true
    }
}
