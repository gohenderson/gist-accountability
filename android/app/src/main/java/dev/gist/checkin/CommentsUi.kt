package dev.gist.checkin

import android.content.Context
import android.view.View

/**
 * Comments for the profile [context] works in ([Comments], in the core), signed with your name
 * as your connections see it, else this device's.
 */
fun Comments(context: Context): Comments = Comments(Db.get(context).core, Profiles.of(context), myName = {
    Connections(context).myName.ifEmpty { Devices(context).name }
})

/** What [thread] is on, by name (for a notification or the comments page), or null. */
fun commentTitle(context: Context, thread: String): String? {
    val store = Store(context)
    store.checkin(thread)?.let { return it.name }
    store.checkins.firstOrNull { it.linkedFrom == thread }?.let { return it.name }
    val linkId = thread.substringBefore('/', "")
    val links = Connections(context)
    val l = links.get(linkId) ?: return null
    return links.shared(l).firstOrNull { it.id == thread.substringAfter('/') }?.name
}

/**
 * "💬 Comment" (none yet), "💬 3" or "💬 3 · 1 new": opens [thread]'s comments ([title]: what they're on).
 * Tagged "comments:<key>".
 */
fun Context.commentsButton(thread: String, title: String, key: String): View {
    val comments = Comments(this)
    val n = comments.count(thread)
    val new = comments.unread(thread)
    val text = when {
        n == 0 -> "💬 Comment"
        new > 0 -> "💬 $n · $new new"
        else -> "💬 $n"
    }
    return textButton(text, if (new > 0) colorOf(R.color.primary) else null) {
        startActivity(CommentsActivity.intent(this, thread, title))
    }.apply {
        tag = "comments:$key"
        contentDescription = if (n == 0) "Comment" else (if (n == 1) "1 comment" else "$n comments") + if (new > 0) ", $new new" else ""
    }
}
