package dev.gist.checkin

import java.util.UUID

/** New ids for check-ins, steps, questions and the like: 8 characters, random. */
object Ids {
    fun newId(): String = UUID.randomUUID().toString().take(8)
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
