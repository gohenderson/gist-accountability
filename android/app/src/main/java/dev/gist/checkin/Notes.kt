package dev.gist.checkin

import android.content.Context

/** Notes: check-ins that never ring ([Checkin.isNote]), and the note a check-in points to. */
object Notes {
    /**
     * The note [c] points to ([Checkin.seeNote]) as it's seen here: one of yours, or, for one
     * from a connection ([link], or the one it was added from), the note that connection shares
     * (or your copy of it). Null when it points to none, or the note's gone.
     */
    fun of(context: Context, c: Checkin, link: Link? = null): Checkin? {
        val id = c.seeNote ?: return null
        val links by lazy { Connections(context) }
        val from = link ?: c.linkId?.let { links.get(it) }
        if (from == null && c.linkId == null) return Store(context).checkin(id)?.takeIf { it.isNote }
        from ?: return null
        links.added(from)[id]?.takeIf { it.isNote }?.let { return it }
        return links.shared(from).firstOrNull { it.id == id && it.isNote }
    }

    /** Your notes, for pointing a check-in at one. */
    fun all(store: Store): List<Checkin> = store.checkins.filter { it.isNote }
}
