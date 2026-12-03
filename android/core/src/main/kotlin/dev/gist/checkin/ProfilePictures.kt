package dev.gist.checkin

import java.io.File

/**
 * A profile's picture's rules: kept as `picture.png` in the profile's own files with a JPEG
 * copy (`picture.jpg`) for your devices and people; when it last changed (the later change
 * wins, removing it too); what a picture from elsewhere may be; and the letter and color shown
 * without one (as the iPhone's GistCore `Profiles`). Android's ProfilePicture decodes, crops
 * and draws.
 */
object ProfilePictures {
    /** Pictures are kept at this size (square). */
    const val SIDE = 256
    /** The most a picture from elsewhere may be. */
    const val MAX_BYTES = 256 * 1024
    const val MAX_SIDE = 1024
    const val PREFS = "picture"
    private const val K_AT = "pictureAt"

    /** The picture in a profile's files folder [dir]. */
    fun file(dir: File) = File(dir, "picture.png")

    /** Its JPEG copy, for your devices and connections. */
    fun jpegFile(dir: File) = File(dir, "picture.jpg")

    /** The JPEG copy is missing or older than the picture: make it again. */
    fun jpegStale(dir: File): Boolean = jpegFile(dir).let { !it.isFile || it.lastModified() < file(dir).lastModified() }

    /** When [profile]'s picture last changed (set or removed), 0 if never; one set before pictures were shared, its file's time. */
    fun changedAt(db: GistDb, profile: String, dir: File): Long {
        val at = db.prefs(profile, PREFS).getLong(K_AT, 0)
        if (at == 0L && file(dir).isFile) return file(dir).lastModified()
        return at
    }

    fun stamp(db: GistDb, profile: String, at: Long) {
        db.prefs(profile, PREFS).edit().putLong(K_AT, at).commit()
    }

    /** A picture from another of your devices, changed there at [at], replaces this one only if that's later. */
    fun takes(at: Long, changedAt: Long): Boolean = at > changedAt

    /** A picture from elsewhere is small enough to show: under [MAX_BYTES], each side 1 to [MAX_SIDE] pixels. */
    fun smallEnough(bytes: Int, width: Int, height: Int): Boolean =
        bytes <= MAX_BYTES && width in 1..MAX_SIDE && height in 1..MAX_SIDE

    /** The letter shown without a picture: the name's first letter (or digit), capitalised. */
    fun initial(name: String): String {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return "?"
        val i = trimmed.indexOfFirst { it.isLetterOrDigit() }.coerceAtLeast(0)
        return String(Character.toChars(trimmed.codePointAt(i))).uppercase()
    }

    /** Letter circles' colors, as RGB (the same on the iPhone). */
    val PALETTE = intArrayOf(0x1E7D5B, 0x3D6FB6, 0x8A4FB0, 0xC0573A, 0xB07A12, 0x2F8A99, 0xB04A7A)

    /** A steady color per profile: its index in [PALETTE]. */
    fun colorIndex(id: String): Int = Math.floorMod(id.ifEmpty { "default" }.hashCode(), PALETTE.size)
}
