package dev.gist.checkin

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.ImageDecoder
import android.net.Uri
import android.view.View
import java.io.File

/**
 * A profile's picture: a small square PNG in the profile's own files, shown round at the top
 * right of every page and in the menu; without one, the first letter of the profile's name.
 *
 * It goes to your other devices (the later change wins, removing it too) and to the people
 * you're connected with, as a small JPEG ([shared]) kept next to it. It isn't backed up.
 */
object ProfilePicture {
    /** Pictures are kept at this size (square). */
    const val SIDE = 256

    fun file(context: Context, id: String): File =
        File(Profiles.filesDir(Profiles.scoped(context, id)), "picture.png")

    fun has(context: Context, id: String): Boolean = file(context, id).isFile

    /** The copy that goes to your devices and connections. */
    private fun jpegFile(context: Context, id: String): File =
        File(Profiles.filesDir(Profiles.scoped(context, id)), "picture.jpg")

    private fun prefs(context: Context, id: String) = Profiles.prefs(Profiles.scoped(context, id), "picture")

    /** When [id]'s picture last changed (set or removed), 0 if never. */
    fun changedAt(context: Context, id: String): Long {
        val at = prefs(context, id).getLong(K_AT, 0)
        if (at == 0L && has(context, id)) return file(context, id).lastModified() // set before pictures were shared
        return at
    }

    private fun stamp(context: Context, id: String, at: Long) {
        prefs(context, id).edit().putLong(K_AT, at).commit()
    }

    /** The picture of [context]'s profile as it goes to devices and people (JPEG), or null without one. */
    fun shared(context: Context): ByteArray? {
        val id = Profiles.of(context)
        if (!has(context, id)) return null
        val jpeg = jpegFile(context, id)
        if (!jpeg.isFile || jpeg.lastModified() < file(context, id).lastModified()) {
            val b = bitmap(context, id) ?: return null
            writeAtomically(jpeg) { b.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, it) }
        }
        return runCatching { jpeg.readBytes() }.getOrNull()
    }

    /**
     * Takes [context]'s profile picture from another of your devices ([jpeg]: null or empty
     * means it was removed there), if it changed there after here ([at]). True when it did.
     */
    fun take(context: Context, jpeg: ByteArray?, at: Long): Boolean {
        val id = Profiles.of(context)
        if (at <= changedAt(context, id)) return false
        if (jpeg == null || jpeg.isEmpty()) {
            file(context, id).delete()
            jpegFile(context, id).delete()
        } else {
            val b = decode(jpeg) ?: return false
            save(context, id, square(b), at)
            writeAtomically(jpegFile(context, id)) { it.write(jpeg) }
        }
        stamp(context, id, at)
        return true
    }

    /** A picture from someone else (a device or a person): decoded if it's a small image, else null. */
    fun decode(bytes: ByteArray): Bitmap? {
        if (bytes.size > MAX_BYTES) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth !in 1..MAX_SIDE || bounds.outHeight !in 1..MAX_SIDE) return null
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    }

    private fun writeAtomically(f: File, write: (java.io.OutputStream) -> Unit) {
        f.parentFile?.mkdirs()
        val tmp = File(f.parentFile, "${f.name}.tmp")
        tmp.outputStream().use(write)
        if (!tmp.renameTo(f)) {
            tmp.delete()
            throw IllegalStateException("Couldn't save the picture")
        }
    }

    /** The picture, or null (none, or unreadable). */
    fun bitmap(context: Context, id: String): Bitmap? {
        val f = file(context, id)
        if (!f.isFile) return null
        val key = "${f.path}@${f.lastModified()}"
        cache[key]?.let { return it }
        return BitmapFactory.decodeFile(f.path)?.also {
            cache.keys.removeAll { k -> k.startsWith("${f.path}@") }
            cache[key] = it
        }
    }

    /** Sets [id]'s picture from an image: the middle square of it, [SIDE] pixels. */
    fun set(context: Context, id: String, uri: Uri) {
        val source = ImageDecoder.createSource(context.contentResolver, uri)
        val image = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            val short = minOf(info.size.width, info.size.height).coerceAtLeast(1)
            val scale = maxOf(1.0, short.toDouble() / SIDE)
            decoder.setTargetSize((info.size.width / scale).toInt().coerceAtLeast(1), (info.size.height / scale).toInt().coerceAtLeast(1))
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
        save(context, id, square(image))
    }

    /** Saves [bitmap] (square) as [id]'s picture, changed at [at]. */
    fun save(context: Context, id: String, bitmap: Bitmap, at: Long = System.currentTimeMillis()) {
        writeAtomically(file(context, id)) { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        jpegFile(context, id).delete()
        stamp(context, id, at)
    }

    fun remove(context: Context, id: String) {
        val had = has(context, id)
        file(context, id).delete()
        jpegFile(context, id).delete()
        if (had) stamp(context, id, System.currentTimeMillis())
    }

    /** The middle square of [b], [SIDE] pixels a side. */
    private fun square(b: Bitmap): Bitmap {
        val side = minOf(b.width, b.height)
        val cropped = Bitmap.createBitmap(b, (b.width - side) / 2, (b.height - side) / 2, side, side)
        return if (side == SIDE) cropped else Bitmap.createScaledBitmap(cropped, SIDE, SIDE, true)
    }

    /** The letter shown without a picture: the name's first letter (or digit), capitalised. */
    fun initial(name: String): String {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return "?"
        val i = trimmed.indexOfFirst { it.isLetterOrDigit() }.coerceAtLeast(0)
        return String(Character.toChars(trimmed.codePointAt(i))).uppercase()
    }

    /** A steady color per profile for its letter's circle. */
    fun colorFor(id: String): Int = PALETTE[Math.floorMod(id.ifEmpty { "default" }.hashCode(), PALETTE.size)]

    private val PALETTE = intArrayOf(
        Color.parseColor("#1E7D5B"), // Gist green
        Color.parseColor("#3D6FB6"),
        Color.parseColor("#8A4FB0"),
        Color.parseColor("#C0573A"),
        Color.parseColor("#B07A12"),
        Color.parseColor("#2F8A99"),
        Color.parseColor("#B04A7A"),
    )

    private val cache = HashMap<String, Bitmap>()

    private const val K_AT = "pictureAt"
    private const val JPEG_QUALITY = 85
    /** The most a picture from elsewhere may be. */
    const val MAX_BYTES = 256 * 1024
    const val MAX_SIDE = 1024
}

/**
 * A round profile picture, or the profile's first letter on a colored circle. [ring] draws a
 * ring around it (the profile you're on, in the menu).
 */
class AvatarView(
    context: Context, val profileId: String, name: String, sizeDp: Int,
    /** What it shows: by default the profile's own picture (someone else's for a connection). */
    shown: Bitmap? = ProfilePicture.bitmap(context, profileId),
) : View(context) {
    /** What it shows without a picture (for tests and talkback). */
    val initial = ProfilePicture.initial(name)
    /** Whether it shows a picture. */
    val showsPicture: Boolean
    var ring: Boolean = false
        set(v) { field = v; invalidate() }

    private val size = context.dp(sizeDp)
    private val picture = shown
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ProfilePicture.colorFor(profileId) }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = context.dp(2).toFloat()
        color = context.colorPrimary
    }
    private val letter = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        textSize = size * 0.45f
    }
    private val shader = picture?.let {
        Paint(Paint.ANTI_ALIAS_FLAG).apply { this.shader = BitmapShader(it, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP) }
    }

    init {
        showsPicture = picture != null
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) = setMeasuredDimension(size, size)

    override fun onDraw(canvas: Canvas) {
        val gap = if (ring) context.dp(4).toFloat() else 0f
        val cx = width / 2f
        val cy = height / 2f
        val r = minOf(width, height) / 2f - gap
        val bmp = picture
        if (bmp != null && shader != null) {
            val m = Matrix()
            val s = (2 * r) / bmp.width
            m.setScale(s, s)
            m.postTranslate(cx - r, cy - r)
            shader.shader.setLocalMatrix(m)
            canvas.drawCircle(cx, cy, r, shader)
        } else {
            canvas.drawCircle(cx, cy, r, fill)
            letter.textSize = 2 * r * 0.45f
            val y = cy - (letter.descent() + letter.ascent()) / 2
            canvas.drawText(initial, cx, y, letter)
        }
        if (ring) canvas.drawCircle(cx, cy, minOf(width, height) / 2f - ringPaint.strokeWidth / 2, ringPaint)
    }
}
