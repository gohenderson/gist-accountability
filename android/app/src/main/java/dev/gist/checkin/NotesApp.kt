package dev.gist.checkin

import android.content.Context

/** The note [c] points to, as it's seen in [context]'s profile ([Notes.of], in the core). */
fun Notes.of(context: Context, c: Checkin, link: Link? = null): Checkin? =
    of(Store(context), { Connections(context) }, c, link)
