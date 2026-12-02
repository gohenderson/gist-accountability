package dev.gist.checkin

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.time.Instant

/**
 * Backup files (YAML). You choose which check-ins go in, and for each whether its history
 * goes too:
 *
 *   format: gist-backup
 *   version: 3
 *   exportedAt: '2026-11-08T…'
 *   checkins: [ …same fields as Store… ]
 *   entries:                      # history, only for check-ins exported with it
 *     '2026-11-07':
 *       <checkinId>:
 *         '21:30': {s: answered, a: {soda: false}}
 *   media:
 *     <checkinId>:
 *       photos: [<base64 JPEG>, …]
 *       video: <base64 MP4>
 *       voice: <base64 audio>     # a voice check-in's recorded clip
 *   comments:                     # only for check-ins exported with their history
 *     <checkinId>:
 *     - {id: …, text: …, name: Jess, mine: false, via: <connection id>, at: <ms>, updatedAt: <ms>}
 *
 * Importing is selective too (see [ImportChoice]): pick check-ins, and for one you already
 * have, update it, replace it, or add it as a copy. Alarm sounds are references to sounds
 * on the phone; if a sound doesn't exist on the new phone, the default alarm sound plays.
 *
 * The app gives it the photos, videos and clips ([media]) and re-arms alarms ([alarms]). On
 * Android, `Backup(context)` makes one for the context's profile.
 */
class Backup(
    private val store: Store,
    private val comments: Comments,
    private val media: MediaFiles,
    private val alarms: Alarms,
    private val clock: Clock = Clock.SYSTEM,
) {
    companion object {
        const val FORMAT = "gist-backup"
        /**
         * 4: questions can take a typed answer (number or text), saved under "v".
         * 5: one-time tasks ("task", and "doneAt" when done), "On a specific date" (days kind
         *    "once" with a "date") and the pick-tasks step ("pickTasks"). Written only when the backup uses either, so other files stay
         *    readable by apps that read 4 (one that doesn't know "once" would ring every day).
         * 6: notes ("note", and "seeNote" on a check-in that points to one) and comments. Written
         *    only when the backup has either, so an app that reads 5 doesn't show a note as a
         *    check-in.
         */
        const val VERSION = 6
        private const val VERSION_WITH_TASKS = 5
        private const val VERSION_WITHOUT_TASKS = 4
        /** The oldest this version reads (3 has no typed answers, so nothing to convert). */
        const val MIN_VERSION = 3

        /** Your check-in that the file's [c] would update or replace: same id, else same name. */
        fun match(local: List<Checkin>, c: Checkin): Checkin? =
            local.firstOrNull { it.id == c.id } ?: local.firstOrNull { it.name.equals(c.name, ignoreCase = true) }

        private fun needsVersion5(c: Checkin): Boolean {
            fun once(r: Repeat?) = r?.kind == Repeat.ONCE
            return c.task || once(c.repeat) || c.times.any { once(it.days) } || c.events.any { once(it.days) } ||
                c.steps.any { it.kind == Steps.PICK_TASKS }
        }

        private fun sortedByDay(entries: JSONObject): JSONObject {
            val out = JSONObject()
            entries.keys().asSequence().sorted().forEach { out.put(it, entries.get(it)) }
            return out
        }

        private fun b64(bytes: ByteArray): String = java.util.Base64.getEncoder().encodeToString(bytes)

        private fun unb64(s: String): ByteArray = try {
            java.util.Base64.getDecoder().decode(s.filterNot { it.isWhitespace() })
        } catch (e: IllegalArgumentException) {
            throw IllegalArgumentException("The backup file is damaged (bad photo or video data).")
        }
    }

    class Media(val photos: List<ByteArray>, val video: ByteArray?, val voice: ByteArray? = null)

    class Contents(
        val checkins: List<Checkin>,
        val entries: JSONObject,
        val media: Map<String, Media>,
        /** Check-in id → its comments (see [Comments.backup]). */
        val comments: Map<String, JSONArray> = emptyMap(),
    ) {
        val days: Int get() = entries.length()

        fun commentCount(checkinId: String): Int = comments[checkinId]?.length() ?: 0

        /** [checkinId]'s history in the file: day → time → result. */
        fun history(checkinId: String): JSONObject {
            val out = JSONObject()
            entries.keys().forEach { day -> entries.optJSONObject(day)?.optJSONObject(checkinId)?.let { out.put(day, it) } }
            return out
        }

        fun historyDays(checkinId: String): Int = history(checkinId).length()
    }

    /** Export [checkinId], with its history (and comments) or without. */
    data class ExportChoice(val checkinId: String, val withHistory: Boolean)

    /** What to do with a check-in from a backup. */
    enum class Mode {
        /** Not on this phone yet: add it. */
        NEW,
        /** Overwrite your check-in's settings and media; keep its history (and add the file's). */
        UPDATE,
        /** Swap your check-in for the file's, history included (yours is deleted). */
        REPLACE,
        /** Keep yours and add the file's as a separate check-in. */
        COPY,
    }

    /** Import the file's [checkinId] this way, with its history (and comments) or without. */
    data class ImportChoice(val checkinId: String, val mode: Mode, val withHistory: Boolean)

    /** Everything, with history. */
    fun allChoices(): List<ExportChoice> = store.checkins.map { ExportChoice(it.id, true) }

    fun export(choices: List<ExportChoice> = allChoices()): String {
        val chosen = choices.associateBy { it.checkinId }
        val checkins = store.checkins.filter { it.id in chosen }
        val entries = JSONObject()
        for (c in checkins) {
            if (chosen[c.id]?.withHistory != true) continue
            val h = store.historyJson(c.id)
            h.keys().forEach { day ->
                val d = entries.optJSONObject(day) ?: JSONObject().also { entries.put(day, it) }
                d.put(c.id, h.getJSONObject(day))
            }
        }
        val arr = JSONArray()
        checkins.forEach { arr.put(store.checkinToJson(it)) }
        val commentsOut = JSONObject()
        for (c in checkins) {
            if (chosen[c.id]?.withHistory != true) continue
            val list = comments.backup(comments.threadOf(c))
            if (list.length() > 0) commentsOut.put(c.id, list)
        }
        val mediaOut = JSONObject()
        for (c in checkins) {
            val m = JSONObject()
            val bg = c.background
            if (bg.kind == Background.PHOTO || bg.kind == Background.SLIDESHOW) {
                val photos = JSONArray()
                media.photos(c.id).forEach { photos.put(b64(it)) }
                if (photos.length() > 0) m.put("photos", photos)
            }
            if (bg.kind == Background.VIDEO) media.video(c.id)?.let { m.put("video", b64(it)) }
            if (c.voice) media.voice(c.id)?.takeIf { it.isNotEmpty() }?.let { m.put("voice", b64(it)) }
            if (m.length() > 0) mediaOut.put(c.id, m)
        }
        val root = JSONObject()
            .put("format", FORMAT)
            .put("version", when {
                commentsOut.length() > 0 || checkins.any { it.note || it.seeNote != null } -> VERSION
                checkins.any { needsVersion5(it) } -> VERSION_WITH_TASKS
                else -> VERSION_WITHOUT_TASKS
            })
            .put("exportedAt", Instant.ofEpochMilli(clock.now()).toString())
            .put("checkins", arr)
            .put("entries", sortedByDay(entries))
            .put("media", mediaOut)
            .apply { if (commentsOut.length() > 0) put("comments", commentsOut) }
        return Yaml.dump(
            root,
            header = "Gist backup. Import it with Settings → Import backup… (you choose what to bring in).\n" +
                "You can edit check-ins here; times are \"HH:mm\", repeat kinds are daily / weekly / monthly / once (a task).",
        )
    }

    /** Reads and checks a backup without changing anything. Throws with a readable message. */
    fun parse(text: String): Contents {
        val root = Yaml.toJson(Yaml.load(text)) as? JSONObject
            ?: throw IllegalArgumentException("This isn't a Gist backup file.")
        if (root.optString("format") != FORMAT) {
            throw IllegalArgumentException("This isn't a Gist backup file.")
        }
        val version = root.optInt("version", 0)
        if (version > VERSION) {
            throw IllegalArgumentException("This backup is from a newer version of Gist. Update the app first.")
        }
        if (version < MIN_VERSION) {
            throw IllegalArgumentException("This backup is from an older version of Gist that this one can't read.")
        }
        try {
            val arr = root.getJSONArray("checkins")
            val checkins = (0 until arr.length()).map { store.checkinFromJson(arr.getJSONObject(it)) }
            if (checkins.map { it.id }.toSet().size != checkins.size) {
                throw IllegalArgumentException("The backup has duplicate check-ins.")
            }
            val entries = root.optJSONObject("entries") ?: JSONObject()
            entries.keys().forEach { day ->
                entries.getJSONObject(day) // each day must be an object of answers
            }
            val media = mutableMapOf<String, Media>()
            val mj = root.optJSONObject("media") ?: JSONObject()
            mj.keys().forEach { id ->
                val m = mj.getJSONObject(id)
                val photos = m.optJSONArray("photos")?.let { a -> (0 until a.length()).map { unb64(a.getString(it)) } }
                val video = m.optString("video", "").ifEmpty { null }?.let { unb64(it) }
                val voice = m.optString("voice", "").ifEmpty { null }?.let { unb64(it) }
                media[id] = Media(photos.orEmpty(), video, voice)
            }
            val comments = mutableMapOf<String, JSONArray>()
            val cj = root.optJSONObject("comments") ?: JSONObject()
            cj.keys().forEach { id ->
                val list = cj.getJSONArray(id)
                (0 until list.length()).forEach { list.getJSONObject(it) } // each must be a comment
                comments[id] = list
            }
            return Contents(checkins, entries, media, comments)
        } catch (e: JSONException) {
            throw IllegalArgumentException("The backup file is damaged: ${e.message}")
        }
    }

    /** Applies [choices] to this phone and re-arms the affected alarms. Returns the check-ins it wrote. */
    fun import(contents: Contents, choices: List<ImportChoice>): List<Checkin> {
        val written = mutableListOf<Checkin>()
        val ids = mutableMapOf<String, String>() // the file's id → the one it got here
        for (choice in choices) {
            val src = contents.checkins.firstOrNull { it.id == choice.checkinId } ?: continue
            val list = store.checkins
            val local = match(list, src)
            val mode = if (local == null && choice.mode != Mode.COPY) Mode.NEW else choice.mode
            val history = contents.history(src.id)
            val target: Checkin = when (mode) {
                Mode.NEW, Mode.COPY -> {
                    val idFree = list.none { it.id == src.id }
                    val id = if (mode == Mode.NEW && idFree) src.id else Store.newId()
                    val names = list.map { it.name.lowercase() }.toSet()
                    val name = if (src.name.lowercase() !in names) src.name else
                        (listOf("${src.name} (imported)") + (2..99).map { "${src.name} (imported $it)" })
                            .first { it.lowercase() !in names }
                    src.copy(id = id, name = name).also { store.checkins = list + it }
                }
                Mode.UPDATE, Mode.REPLACE -> {
                    val keep = local!!
                    alarms.cancel(keep.id)
                    src.copy(id = keep.id).also { n -> store.checkins = list.map { if (it.id == keep.id) n else it } }
                }
            }
            // Media follows the file's settings.
            media.delete(target.id)
            contents.media[src.id]?.let { m ->
                m.photos.take(Background.MAX_PHOTOS).forEachIndexed { i, bytes -> media.putPhoto(target.id, i, bytes) }
                m.video?.let { media.putVideo(target.id, it) }
                m.voice?.let { media.putVoice(target.id, it) }
            }
            var final = target
            if (target.background.hasMedia && !media.ready(target.id, target.background)) {
                final = target.copy(background = target.background.copy(kind = Background.NONE))
                store.updateCheckin(target.id) { final }
            }
            when (mode) {
                Mode.REPLACE -> store.putHistory(target.id, if (choice.withHistory) history else JSONObject(), merge = false)
                Mode.UPDATE -> if (choice.withHistory) store.putHistory(target.id, history, merge = true)
                else -> if (choice.withHistory) store.putHistory(target.id, history, merge = false)
            }
            if (choice.withHistory) contents.comments[src.id]?.let { list ->
                val thread = comments.threadOf(final)
                comments.restore(thread, list, keepIds = thread == comments.threadOf(src))
            }
            alarms.schedule(final)
            written += final
            ids[src.id] = final.id
        }
        // A check-in that points to a note imported under another id points to it there.
        val result = written.map { w ->
            val to = w.seeNote?.let { ids[it] }
            if (to == null || to == w.seeNote) w else w.copy(seeNote = to).also { n -> store.updateCheckin(w.id) { n } }
        }
        store.prunePending()
        return result
    }
}

/**
 * A check-in's photos, video and voice clip, as the app keeps them (on Android, files in the
 * profile's own storage: Backgrounds). Backups read and write them through this.
 */
interface MediaFiles {
    /** The photos, in order. */
    fun photos(checkinId: String): List<ByteArray>
    fun video(checkinId: String): ByteArray?
    fun voice(checkinId: String): ByteArray?
    fun hasPhotos(checkinId: String): Boolean = photos(checkinId).isNotEmpty()
    fun hasVideo(checkinId: String): Boolean = video(checkinId) != null
    fun putPhoto(checkinId: String, index: Int, bytes: ByteArray)
    fun putVideo(checkinId: String, bytes: ByteArray)
    fun putVoice(checkinId: String, bytes: ByteArray)
    /** Removes all of [checkinId]'s media. */
    fun delete(checkinId: String)

    /** Whether [checkinId] has the media [bg] shows. */
    fun ready(checkinId: String, bg: Background): Boolean = when (bg.kind) {
        Background.PHOTO, Background.SLIDESHOW -> hasPhotos(checkinId)
        Background.VIDEO -> hasVideo(checkinId)
        else -> false
    }
}

/** The phone's alarms for check-ins (on Android, AlarmScheduler): armed for a check-in's next times, or cancelled. */
interface Alarms {
    fun schedule(c: Checkin)
    fun cancel(checkinId: String)
}
