package dev.gist.checkin

import java.util.UUID

/** New ids for check-ins, steps, questions and the like: 8 characters, random. */
object Ids {
    fun newId(): String = GoCore.pickChecked(GoCore.CODES, { "newId" }, { UUID.randomUUID().toString().take(8) }, { it.newId() }) { g, _ ->
        g.newId().let { if (ID.matches(it)) null else "made $it" }
    }

    /** What an id looks like: 8 lowercase hex digits. */
    val ID = Regex("[0-9a-f]{8}")
}

/** Who may do a shared task. */
object Assign {
    /** Checkin.assignee: only you. */
    const val ME = "me"
    /** Checkin.linkedAssignee, as the other side sees a shared task. */
    const val ANYONE = "anyone"
    const val YOU = "you"
    const val OWNER = "owner"
    const val OTHER = "other"
}
