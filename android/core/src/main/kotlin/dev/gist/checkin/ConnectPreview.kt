package dev.gist.checkin

import org.json.JSONArray
import org.json.JSONObject

/**
 * What a connection code says about the side that showed it, so the side scanning it can check
 * it's connecting to the right device, the right way, before anything is saved: who (their
 * name, their device's), how (automatic or manual), what for (your devices, or a person) and, for
 * your own devices, a few of the check-ins and tasks there. It goes through [Handshake] before
 * the connection is made, not in the QR code.
 */
data class ConnectPreview(
    /** Their name (a person), or the owner's (your devices). */
    val name: String? = null,
    /** The device showing the code. */
    val device: String? = null,
    /** A few check-in and task names (your devices only: a person shares nothing yet). */
    val sample: List<String> = emptyList(),
    /** How many check-ins and tasks there are in all (your devices only). */
    val count: Int = 0,
) {
    fun encode(): String = GoCore.pickChecked(GoCore.LINKS, { "encodePreview" }, ::encodeKotlin, { it.encodePreview(this) }) { g, k ->
        val mine = decodeKotlin(k)
        val theirs = g.decodePreview(k)
        val goEncoded = g.encodePreview(this)
        when {
            theirs != mine -> "decodes Kotlin's as $theirs"
            decodeKotlin(goEncoded) != mine -> "encodes it as $goEncoded"
            else -> null
        }
    }

    private fun encodeKotlin(): String {
        val o = JSONObject()
        name?.let { o.put("n", it) }
        device?.let { o.put("d", it) }
        if (sample.isNotEmpty()) o.put("s", JSONArray(sample)).put("c", count)
        return java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(o.toString().toByteArray())
    }

    companion object {
        /** How many names go in the sample, and how long each can be. */
        const val SAMPLE = 3
        const val NAME_MAX = 40

        fun decode(text: String): ConnectPreview? =
            GoCore.pick(GoCore.LINKS, { "decodePreview" }, { decodeKotlin(text) }) { it.decodePreview(text) }

        internal fun decodeKotlin(text: String): ConnectPreview? = runCatching {
            val o = JSONObject(String(java.util.Base64.getUrlDecoder().decode(text)))
            val s = o.optJSONArray("s")
            ConnectPreview(
                name = o.optString("n").trim().take(64).ifEmpty { null },
                device = o.optString("d").trim().take(64).ifEmpty { null },
                sample = if (s == null) emptyList() else (0 until minOf(s.length(), SAMPLE)).map { s.getString(it).take(NAME_MAX) },
                count = o.optInt("c").coerceAtLeast(0),
            )
        }.getOrNull()

        /**
         * What this side shows: [kind] 'd' your devices (with a sample of [checkins]), 'c' a
         * person. [me]: your name; [device]: this device's.
         */
        fun of(me: String, device: String, checkins: List<Checkin>, kind: Char): ConnectPreview {
            val name = me.trim().ifEmpty { null }
            if (kind != 'd') return ConnectPreview(name = name, device = device)
            val shown = (checkins.filter { it.enabled } + checkins.filterNot { it.enabled }).take(SAMPLE)
                .map { it.name.trim().let { n -> if (n.length > NAME_MAX) n.take(NAME_MAX - 1) + "…" else n } }
            return ConnectPreview(name = name, device = device, sample = shown, count = checkins.size)
        }
    }
}
