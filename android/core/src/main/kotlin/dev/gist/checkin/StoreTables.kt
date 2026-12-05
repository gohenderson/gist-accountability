package dev.gist.checkin

import org.json.JSONObject
import java.time.LocalDate

/**
 * Check-ins, results and the waiting list as database rows: reading and writing them on a
 * given database ([Sql]), for [Store] and for the app's import from the old preferences files.
 */
object CheckinRows {
    private const val TIME = "time"

    /** Replaces profile [p]'s check-ins with [list], in its order. */
    fun write(w: SqlTx, p: String, list: List<Checkin>) {
        w.delete("checkin", "profile_id = ?", p) // their triggers, steps, questions and shares go too
        list.forEachIndexed { i, c -> insert(w, p, i, c) }
    }

    private fun insert(w: SqlTx, p: String, position: Int, c: Checkin) {
        val (alert, sound) = when (c.soundUri) {
            Checkin.SILENT -> "vibrate" to null
            Checkin.QUIET -> "quiet" to null
            else -> "sound" to c.soundUri
        }
        w.insert("checkin", values {
            this["profile_id"] = p
            this["id"] = c.id
            this["position"] = position
            this["kind"] = if (c.task) "task" else "checkin"
            this["name"] = c.name
            this["description"] = c.description
            this["category"] = c.category
            this["enabled"] = bit(c.enabled)
            this["about_yesterday"] = bit(c.aboutYesterday)
            this["commitment"] = c.commitment
            this["alert"] = alert
            this["sound_uri"] = sound
            this["sound_title"] = c.soundTitle
            this["snooze_minutes"] = c.snoozeMinutes
            this["voice_source"] = c.voiceSource
            this["voice_text"] = c.voiceText
            this["voice_headphones_only"] = bit(c.voiceHeadphonesOnly)
            putRepeat(this, "repeat", c.repeat)
            this["background_kind"] = c.background.kind
            this["background_interval_sec"] = c.background.intervalSec
            this["background_caption"] = c.background.caption
            this["time_commitment"] = c.timeCommitment
            this["follows_up_id"] = c.followsUp
            this["assignee"] = c.assignee
            this["done_at"] = c.doneAt
            this["done_by"] = c.doneBy
            this["backlog_at"] = c.backlogAt
            this["linked_from"] = c.linkedFrom
            this["linked_assignee"] = c.linkedAssignee
            this["linked_gone"] = bit(c.linkedGone)
            this["linked_done_at"] = c.linkedDoneAt
            this["updated_at"] = c.updatedAt
            this["is_note"] = bit(c.note)
            this["note_id"] = c.seeNote
        })
        var t = 0
        c.times.forEach { time ->
            w.insert("checkin_trigger", trigger(p, c.id, t++).apply {
                this["kind"] = TIME
                this["hour"] = time.hour
                this["minute"] = time.minute
                time.days?.let { putRepeat(this, "repeat", it) }
                this["where_mode"] = time.where
                putPlace(this, time.place)
                this["once_per_day"] = bit(true)
                this["min_run_minutes"] = 0
            })
        }
        c.events.forEach { e ->
            w.insert("checkin_trigger", trigger(p, c.id, t++).apply {
                this["kind"] = e.kind
                putRepeat(this, "repeat", e.days)
                this["where_mode"] = e.where
                putPlace(this, e.place)
                this["window_start_min"] = e.windowStart?.let { it.hour * 60 + it.minute }
                this["window_end_min"] = e.windowEnd?.let { it.hour * 60 + it.minute }
                this["once_per_day"] = bit(e.oncePerDay)
                this["min_run_minutes"] = e.minRunMinutes
            })
        }
        c.steps.forEachIndexed { si, s ->
            w.insert("step", values {
                this["profile_id"] = p
                this["checkin_id"] = c.id
                this["position"] = si
                this["id"] = s.id
                this["kind"] = s.kind
                this["math_count"] = s.mathCount
                this["math_level"] = s.mathLevel
                this["scan_code"] = s.scanCode
                this["scan_label"] = s.scanLabel
                this["pick_count"] = s.pickCount
            })
            s.questions.forEachIndexed { qi, q ->
                w.insert("question", values {
                    this["profile_id"] = p
                    this["checkin_id"] = c.id
                    this["step_position"] = si
                    this["position"] = qi
                    this["id"] = q.id
                    this["text"] = q.text
                    this["type"] = q.type
                    this["yes_is_good"] = bit(q.yesIsGood)
                })
            }
        }
        c.sharedWith.forEach { link ->
            w.insert("checkin_share", values {
                this["profile_id"] = p
                this["checkin_id"] = c.id
                this["connection_id"] = link
            })
        }
    }

    private fun trigger(p: String, id: String, position: Int) = values {
        this["profile_id"] = p
        this["checkin_id"] = id
        this["position"] = position
    }

    private fun putPlace(v: MutableMap<String, Any?>, place: Place?) {
        if (place == null) return
        v["place_name"] = place.name
        v["place_lat"] = place.lat
        v["place_lon"] = place.lon
        v["place_radius_m"] = place.radiusM
    }

    /** A repeat as its kind, its days as bits (bit 0: the last day of the month) and its date. */
    private fun putRepeat(v: MutableMap<String, Any?>, prefix: String, r: Repeat) {
        v["${prefix}_kind"] = r.kind
        v["${prefix}_days"] = r.days.fold(0L) { bits, d -> bits or (1L shl (if (d == Repeat.LAST_DAY) 0 else d)) }
        v["${prefix}_date"] = r.date?.toString()
    }

    private fun repeat(kind: String?, bits: Long?, date: String?): Repeat? {
        if (kind == null) return null
        val days = (0..31).filter { bits != null && bits and (1L shl it) != 0L }.map { if (it == 0) Repeat.LAST_DAY else it }.toSet()
        return Repeat(kind, days, date?.let { runCatching { LocalDate.parse(it) }.getOrNull() })
    }

    private fun minutes(m: Int?) = m?.let { AlarmTime(it / 60, it % 60) }

    /** Profile [p]'s check-ins, in order. */
    fun read(r: Sql, p: String): List<Checkin> {
        val shares = HashMap<String, MutableSet<String>>()
        r.query("SELECT checkin_id, connection_id FROM checkin_share WHERE profile_id = ?", p).forEach { c ->
            shares.getOrPut(c.str("checkin_id")) { mutableSetOf() }.add(c.str("connection_id"))
        }
        val questions = HashMap<Pair<String, Int>, MutableList<Question>>()
        r.query("SELECT * FROM question WHERE profile_id = ? ORDER BY checkin_id, step_position, position", p).forEach { c ->
            questions.getOrPut(c.str("checkin_id") to c.int("step_position")) { mutableListOf() }
                .add(Question(c.str("id"), c.str("text"), c.bool("yes_is_good"), c.str("type")))
        }
        val steps = HashMap<String, MutableList<StepConfig>>()
        r.query("SELECT * FROM step WHERE profile_id = ? ORDER BY checkin_id, position", p).forEach { c ->
            val id = c.str("checkin_id")
            steps.getOrPut(id) { mutableListOf() }.add(StepConfig(
                id = c.str("id"),
                kind = c.str("kind"),
                mathCount = c.int("math_count"),
                mathLevel = c.int("math_level"),
                scanCode = c.strOrNull("scan_code"),
                scanLabel = c.str("scan_label"),
                questions = questions[id to c.int("position")] ?: emptyList(),
                pickCount = c.int("pick_count"),
            ))
        }
        val times = HashMap<String, MutableList<AlarmTime>>()
        val events = HashMap<String, MutableList<Trigger>>()
        r.query("SELECT * FROM checkin_trigger WHERE profile_id = ? ORDER BY checkin_id, position", p).forEach { c ->
            val id = c.str("checkin_id")
            val place = c.longOrNull("place_radius_m")?.let {
                Place(c.strOrNull("place_name") ?: "Place", c.dbl("place_lat"), c.dbl("place_lon"), it.toInt())
            }
            val days = repeat(c.strOrNull("repeat_kind"), c.longOrNull("repeat_days"), c.strOrNull("repeat_date"))
            val kind = c.str("kind")
            if (kind == TIME) {
                times.getOrPut(id) { mutableListOf() }
                    .add(AlarmTime(c.int("hour"), c.int("minute"), days, c.str("where_mode"), place))
            } else {
                events.getOrPut(id) { mutableListOf() }.add(Trigger(
                    kind = kind,
                    place = place,
                    where = c.str("where_mode"),
                    windowStart = minutes(c.intOrNull("window_start_min")),
                    windowEnd = minutes(c.intOrNull("window_end_min")),
                    oncePerDay = c.bool("once_per_day"),
                    minRunMinutes = c.int("min_run_minutes"),
                    days = days ?: Repeat.EVERY_DAY,
                ))
            }
        }
        return r.query("SELECT * FROM checkin WHERE profile_id = ? ORDER BY position", p).map { c ->
            val id = c.str("id")
            Checkin(
                id = id,
                name = c.str("name"),
                times = times[id] ?: emptyList(),
                repeat = repeat(c.str("repeat_kind"), c.long("repeat_days"), c.strOrNull("repeat_date")) ?: Repeat.EVERY_DAY,
                enabled = c.bool("enabled"),
                aboutYesterday = c.bool("about_yesterday"),
                steps = steps[id] ?: emptyList(),
                soundUri = when (c.str("alert")) {
                    "vibrate" -> Checkin.SILENT
                    "quiet" -> Checkin.QUIET
                    else -> c.strOrNull("sound_uri")
                },
                soundTitle = c.str("sound_title"),
                background = Background(c.str("background_kind"), c.int("background_interval_sec"), c.str("background_caption")),
                events = events[id] ?: emptyList(),
                category = c.str("category"),
                commitment = c.str("commitment"),
                snoozeMinutes = c.int("snooze_minutes"),
                voiceSource = c.str("voice_source"),
                voiceText = c.str("voice_text"),
                voiceHeadphonesOnly = c.bool("voice_headphones_only"),
                task = c.str("kind") == "task",
                doneAt = c.longOrNull("done_at"),
                backlogAt = c.longOrNull("backlog_at"),
                description = c.str("description"),
                timeCommitment = c.str("time_commitment"),
                followsUp = c.strOrNull("follows_up_id"),
                sharedWith = shares[id] ?: emptySet(),
                assignee = c.str("assignee"),
                doneBy = c.strOrNull("done_by"),
                linkedFrom = c.strOrNull("linked_from"),
                linkedAssignee = c.str("linked_assignee"),
                linkedGone = c.bool("linked_gone"),
                linkedDoneAt = c.longOrNull("linked_done_at"),
                updatedAt = c.longOrNull("updated_at"),
                note = c.bool("is_note"),
                seeNote = c.strOrNull("note_id"),
            )
        }
    }
}

/** A row's values, as [SqlTx.insert] takes them. */
private inline fun values(block: MutableMap<String, Any?>.() -> Unit): MutableMap<String, Any?> = LinkedHashMap<String, Any?>().apply(block)

/**
 * Results: one row per check-in, day and time, and one per answer. [Slot] is a result as
 * stored, with when it was last changed (for syncing) and any fields this version doesn't
 * know. Their JSON (for backups and your other devices) is the shape Gist always used:
 * {"s": status, "a": {question: yes/no}, "v": {question: value}, "early", "soft", "w", ...}.
 */
object ResultRows {
    data class Slot(val result: SlotResult, val changedAt: Long? = null, val extra: JSONObject? = null) {
        // Extras by content (JSONObject compares by identity).
        override fun equals(other: Any?): Boolean =
            other is Slot && result == other.result && changedAt == other.changedAt && extra?.toString() == other.extra?.toString()

        override fun hashCode(): Int = 31 * (31 * result.hashCode() + (changedAt?.hashCode() ?: 0)) + (extra?.toString()?.hashCode() ?: 0)
    }

    private val KNOWN = setOf("s", "a", "v", "early", "soft", "w", "rangAt", "took")

    fun put(w: SqlTx, p: String, checkinId: String, day: String, time: String, slot: Slot) {
        w.delete("slot_result", "profile_id = ? AND checkin_id = ? AND day = ? AND time = ?", p, checkinId, day, time) // and its answers
        val r = slot.result
        w.insert("slot_result", values {
            this["profile_id"] = p
            this["checkin_id"] = checkinId
            this["day"] = day
            this["time"] = time
            this["status"] = r.status
            this["early"] = bit(r.early)
            this["soft"] = bit(r.soft)
            this["rang_at"] = r.rangAt
            r.took?.let { this["took_start_s"] = it.start; this["took_steps_s"] = it.steps }
            this["changed_at"] = slot.changedAt
            this["extra"] = slot.extra?.takeIf { it.length() > 0 }?.toString()
        })
        (r.answers.keys + r.values.keys).forEach { q ->
            w.insert("answer", values {
                this["profile_id"] = p
                this["checkin_id"] = checkinId
                this["day"] = day
                this["time"] = time
                this["question_id"] = q
                r.answers[q]?.let { this["yes_no"] = bit(it) }
                this["value"] = r.values[q]
            })
        }
    }

    fun delete(w: SqlTx, p: String, checkinId: String, day: String? = null, time: String? = null) {
        val where = StringBuilder("profile_id = ? AND checkin_id = ?")
        val args = mutableListOf(p, checkinId)
        day?.let { where.append(" AND day = ?"); args.add(it) }
        time?.let { where.append(" AND time = ?"); args.add(it) }
        w.delete("slot_result", where.toString(), *args.toTypedArray())
    }

    /** Results matching [where] (on profile_id, checkin_id, day, time): checkin id → day → time → slot. */
    fun query(r: Sql, where: String, vararg args: String): Map<String, Map<String, Map<String, Slot>>> {
        data class Key(val id: String, val day: String, val time: String)
        val answers = HashMap<Key, MutableMap<String, Boolean>>()
        val values = HashMap<Key, MutableMap<String, String>>()
        r.query("SELECT * FROM answer WHERE $where", *args).forEach { c ->
            val k = Key(c.str("checkin_id"), c.str("day"), c.str("time"))
            c.intOrNull("yes_no")?.let { answers.getOrPut(k) { mutableMapOf() }[c.str("question_id")] = it != 0 }
            c.strOrNull("value")?.let { values.getOrPut(k) { mutableMapOf() }[c.str("question_id")] = it }
        }
        val out = sortedMapOf<String, java.util.SortedMap<String, java.util.SortedMap<String, Slot>>>()
        r.query("SELECT * FROM slot_result WHERE $where", *args).forEach { c ->
            val k = Key(c.str("checkin_id"), c.str("day"), c.str("time"))
            val steps = c.intOrNull("took_steps_s")
            val result = SlotResult(
                status = c.str("status"),
                answers = answers[k] ?: emptyMap(),
                early = c.bool("early"),
                soft = c.bool("soft"),
                values = values[k] ?: emptyMap(),
                rangAt = c.longOrNull("rang_at"),
                took = steps?.let { Took(c.intOrNull("took_start_s"), it) },
            )
            val extra = c.strOrNull("extra")?.let { runCatching { JSONObject(it) }.getOrNull() }
            out.getOrPut(k.id) { sortedMapOf() }.getOrPut(k.day) { sortedMapOf() }[k.time] = Slot(result, c.longOrNull("changed_at"), extra)
        }
        return out
    }

    fun toJson(s: Slot): JSONObject {
        val r = s.result
        val o = JSONObject()
        s.extra?.let { e -> e.keys().forEach { k -> if (k !in KNOWN) o.put(k, e.get(k)) } }
        val a = JSONObject()
        r.answers.forEach { (k, v) -> a.put(k, v) }
        o.put("s", r.status).put("a", a).put("early", r.early)
        s.changedAt?.let { o.put("w", it) }
        if (r.soft) o.put("soft", true)
        if (r.values.isNotEmpty()) o.put("v", valuesToJson(r.values))
        r.rangAt?.let { o.put("rangAt", it) }
        r.took?.let { t -> o.put("took", JSONObject().apply { t.start?.let { put("start", it) }; put("steps", t.steps) }) }
        return o
    }

    fun fromJson(o: JSONObject): Slot {
        val a = o.optJSONObject("a")
        val answers = mutableMapOf<String, Boolean>()
        a?.keys()?.forEach { k -> answers[k] = a.optBoolean(k) }
        val took = o.optJSONObject("took")?.takeIf { it.has("steps") }?.let { t ->
            Took(if (t.has("start")) t.optInt("start") else null, t.optInt("steps"))
        }
        val result = SlotResult(o.optString("s", SlotResult.ANSWERED), answers, o.optBoolean("early", false),
            o.optBoolean("soft", false), valuesFromJson(o.optJSONObject("v")),
            if (o.has("rangAt")) o.optLong("rangAt") else null, took)
        val extra = JSONObject().apply { o.keys().forEach { k -> if (k !in KNOWN) put(k, o.get(k)) } }
        return Slot(result, if (o.has("w")) o.optLong("w") else null, extra.takeIf { it.length() > 0 })
    }

    /** Numbers are kept as numbers (so a backup reads `weight: 182.4`), anything else as text. */
    private fun valuesToJson(values: Values): JSONObject = JSONObject().apply {
        values.forEach { (k, v) ->
            val n = Question.cleanNumber(v)
            if (n != null && n == v) put(k, java.math.BigDecimal(n)) else put(k, v)
        }
    }

    private fun valuesFromJson(o: JSONObject?): Values {
        if (o == null) return emptyMap()
        val out = mutableMapOf<String, String>()
        o.keys().forEach { k ->
            when (val v = o.opt(k)) {
                is Number -> out[k] = java.math.BigDecimal(v.toString()).stripTrailingZeros().toPlainString()
                is String -> out[k] = v
                else -> {}
            }
        }
        return out
    }
}

/** What's waiting to be answered, in the order it came. */
object PendingRows {
    fun write(w: SqlTx, p: String, list: List<Pending>) {
        w.delete("pending", "profile_id = ?", p)
        list.distinct().forEachIndexed { i, x ->
            w.insert("pending", values {
                this["profile_id"] = p
                this["seq"] = i
                this["checkin_id"] = x.checkinId
                this["day"] = x.day
                this["time"] = x.time
                this["practice"] = bit(x.practice)
            })
        }
    }

    fun read(r: Sql, p: String): List<Pending> =
        r.query("SELECT * FROM pending WHERE profile_id = ? ORDER BY seq", p).map { c ->
            Pending(c.str("checkin_id"), c.str("day"), c.str("time"), c.bool("practice"))
        }
}

/** Check-ins deleted here or on your other devices: id → when. */
object DeletedRows {
    fun write(w: SqlTx, p: String, map: Map<String, Long>) {
        w.delete("deleted_item", "profile_id = ?", p)
        map.forEach { (id, at) ->
            w.insert("deleted_item", values {
                this["profile_id"] = p
                this["item_id"] = id
                this["deleted_at"] = at
            })
        }
    }

    fun read(r: Sql, p: String): Map<String, Long> =
        r.query("SELECT item_id, deleted_at FROM deleted_item WHERE profile_id = ?", p)
            .map { c -> c.str("item_id") to c.long("deleted_at") }.toMap()
}
