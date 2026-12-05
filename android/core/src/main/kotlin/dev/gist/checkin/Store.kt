package dev.gist.checkin

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * One profile's check-ins and tasks, results, waiting list and settings, kept in the database
 * ([GistDb]): check-ins, results, the waiting list and deletions in their own tables, settings
 * as key-value rows ([DbPrefs], under [PREFS]). [clock] is when "now" is (the tests set it).
 * On Android, `Store(context)` makes one for the context's profile.
 *
 * Results go to backups and your other devices as JSON, per day, check-in and time:
 *   { "2026-11-07": { "<checkinId>": { "21:30": { "s": "answered", "a": { "<questionId>": true },
 *                                                "v": { "<questionId>": 182.4 }, "early": false } } } }
 * ("v": typed answers, numbers as numbers and text as text, "" when left empty; only when there are some.
 *  "rangAt": when a waiting time first rang, epoch ms. "took": {"start": s, "steps": s}, how long a
 *  check-in that counts took: from ringing to Start check-in (none when done early), and doing it.
 *  "w": when it last changed, while syncing your devices.) See [ResultRows].
 */
class Store(private val db: GistDb, val profile: String, private val clock: Clock = Clock.SYSTEM) {
    private val prefs = db.prefs(profile, PREFS)
    private val lock get() = db.sql.lock

    // ------------------------------------------------------------ check-ins

    /** Before any are saved: the examples (a fresh install's Morning and Evening). */
    var checkins: List<Checkin>
        get() {
            synchronized(lock) {
                db.checkinCache[profile]?.let { return it }
                if (!prefs.getBoolean(K_CHECKINS_SAVED, false)) return DEFAULT_CHECKINS
                return CheckinRows.read(db.sql, profile).also { db.checkinCache[profile] = it }
            }
        }
        set(v) = synchronized(lock) { writeCheckins(v) }

    private fun writeCheckins(v: List<Checkin>) {
            // A task that's just gone into the backlog (new, or turned off) gets stamped,
            // unless the caller set the time itself (a restored backup).
            val saved = prefs.getBoolean(K_CHECKINS_SAVED, false)
            val was = if (saved) checkins.associateBy { it.id } else emptyMap()
            val now = clock.now()
            val list = v.map { c0 ->
                val old = was[c0.id]
                val entered = c0.inBacklog && old?.inBacklog != true && c0.backlogAt == old?.backlogAt
                var c = if (entered) c0.copy(backlogAt = now) else c0
                // Changed here (not arriving from another device with its own time): stamp it.
                if (tracking && c.updatedAt == old?.updatedAt && (old == null || c.copy(updatedAt = null) != old.copy(updatedAt = null))) {
                    c = c.copy(updatedAt = now)
                }
                c
            }.distinctBy { it.id }
            // Deleted: remembered, so your other devices delete it too.
            val gone = was.keys - v.map { it.id }.toSet()
            if (tracking && gone.isNotEmpty()) {
                val d = deleted.toMutableMap()
                gone.forEach { d.putIfAbsent(it, now) }
                deleted = d
            }
            // Reordered (not just added to or deleted from): your other devices take the new order.
            val reordered = tracking && run {
                val newIds = list.map { it.id }
                val kept = newIds.toSet()
                was.keys.filter { it in kept } != newIds.filter { it in was }
            }
            db.checkinCache.remove(profile)
            db.tx { w ->
                CheckinRows.write(w, profile, list)
                // Deleted: its comments go too.
                gone.forEach { w.delete("comment", "profile_id = ? AND thread = ?", profile, it) }
                if (!saved) prefs.edit().putBoolean(K_CHECKINS_SAVED, true).commit()
                if (reordered) prefs.edit().putLong(K_ORDER_AT, now).commit()
            }
            db.checkinCache[profile] = list
    }

    /** When the order of your list last changed here (or on your other devices); 0 if never since syncing. */
    var orderAt: Long
        get() = prefs.getLong(K_ORDER_AT, 0)
        set(v) { prefs.edit().putLong(K_ORDER_AT, v).commit() }

    /**
     * Keeping track of when things change and what's deleted, for syncing your own devices
     * (on once they're set up: see Devices).
     */
    var tracking: Boolean
        get() = prefs.getBoolean(K_TRACKING, false)
        set(v) { prefs.edit().putBoolean(K_TRACKING, v).commit() }

    /** Check-ins deleted here or on your other devices: id → when (so they stay deleted everywhere). */
    var deleted: Map<String, Long>
        get() = DeletedRows.read(db.sql, profile)
        set(v) { db.tx { DeletedRows.write(it, profile, v) } }

    /**
     * This device rings for check-ins (on by default). Off: they remind quietly here, like No
     * alarm, and wait on the start page, where you can still check in or dismiss them. Not
     * shared with your other devices.
     */
    var ringHere: Boolean
        get() = prefs.getBoolean(K_RING_HERE, true)
        set(v) { prefs.edit().putBoolean(K_RING_HERE, v).commit() }

    /** Tasks done in the last [days] days. */
    fun tasksDoneSince(days: Int): Int {
        val since = clock.now() - days * DAY_MS
        return checkins.count { it.taskDone && it.doneAt!! >= since }
    }

    /** Tasks that went into the backlog in the last [days] days (even if picked since). */
    fun tasksBackloggedSince(days: Int): Int {
        val since = clock.now() - days * DAY_MS
        return checkins.count { it.isTask && (it.backlogAt ?: 0) >= since }
    }

    fun checkin(id: String): Checkin? = checkins.firstOrNull { it.id == id }

    fun updateCheckin(id: String, change: (Checkin) -> Checkin) {
        checkins = checkins.map { if (it.id == id) change(it) else it }
    }

    // ------------------------------------------------------------ pending

    /**
     * What's waiting that the alarm deals with: everything except "no alarm" check-ins
     * (Checkin.QUIET), which wait quietly on the start page and in their own notification.
     */
    val alarmPending: List<Pending>
        get() = pending.filter { it.practice || (ringHere && checkin(it.checkinId)?.quiet != true) }

    var pending: List<Pending>
        get() = PendingRows.read(db.sql, profile)
        set(v) { db.tx { PendingRows.write(it, profile, v) } }

    fun addPending(p: Pending) {
        val list = pending
        if (p !in list) pending = list + p
    }

    fun removePending(p: Pending) {
        pending = pending.filter { it != p }
    }

    /** Drop pending check-ins that were deleted. */
    fun prunePending() {
        val ids = checkins.map { it.id }.toSet()
        val list = pending
        val kept = list.filter { it.checkinId in ids }
        if (kept.size != list.size) pending = kept
    }

    // ------------------------------------------------------------ results

    fun result(day: String, checkinId: String, time: String): SlotResult? = slot(day, checkinId, time)?.result

    private fun slot(day: String, checkinId: String, time: String): ResultRows.Slot? =
        ResultRows.query(db.sql, "profile_id = ? AND checkin_id = ? AND day = ? AND time = ?", profile, checkinId, day, time)[checkinId]?.get(day)?.get(time)

    /** One check-in's results on one day, by time. */
    fun results(day: String, checkinId: String): Map<String, SlotResult> =
        ResultRows.query(db.sql, "profile_id = ? AND checkin_id = ? AND day = ?", profile, checkinId, day)[checkinId]
            ?.get(day)?.mapValues { it.value.result } ?: emptyMap()

    /**
     * One check-in's results for every day, oldest first: day → time → result. This is what
     * the stats read, so soft and voice results are left out (unless [includeSoft]); a check-in
     * that isn't strict right now has no stats at all.
     */
    fun allResults(checkinId: String, includeSoft: Boolean = false): Map<String, Map<String, SlotResult>> {
        if (!includeSoft && checkin(checkinId)?.counted == false) return emptyMap()
        val all = ResultRows.query(db.sql, "profile_id = ? AND checkin_id = ?", profile, checkinId)[checkinId] ?: return emptyMap()
        val out = sortedMapOf<String, Map<String, SlotResult>>()
        all.forEach { (day, slots) ->
            val r = slots.mapValues { it.value.result }.filterValues { includeSoft || !it.soft }
            if (r.isNotEmpty()) out[day] = r
        }
        return out
    }

    /** Is this time finished or skipped (so its alarm shouldn't ring)? */
    fun isClosed(day: String, checkinId: String, time: String): Boolean =
        result(day, checkinId, time)?.closed == true

    /** Answers for one time (merged into any already saved for it). */
    fun saveAnswers(day: String, checkinId: String, time: String, answers: Answers, early: Boolean = false,
                    values: Values = emptyMap(), took: Took? = null) {
        val prev = result(day, checkinId, time)
        val merged = (prev?.answers ?: emptyMap()) + answers
        // An empty value ("" : asked, left empty) replaces one saved before (fixing a day in History).
        val mergedValues = (prev?.values ?: emptyMap()) + values
        // Fixing a day in History keeps how long it took the first time.
        put(day, checkinId, time, SlotResult(SlotResult.ANSWERED, merged, early || prev?.early == true,
            values = mergedValues, took = took ?: prev?.took))
    }

    /** A check-in without questions was completed. */
    fun markDone(day: String, checkinId: String, time: String, early: Boolean = false, took: Took? = null) =
        put(day, checkinId, time, SlotResult(SlotResult.DONE, early = early, took = took))

    /** The alarm rang (at [at]). Doesn't overwrite a time that's already rung, finished or skipped. */
    fun markRang(day: String, checkinId: String, time: String, at: Long = clock.now()) {
        if (result(day, checkinId, time) == null) put(day, checkinId, time, SlotResult(SlotResult.RANG, rangAt = at))
    }

    fun markSkipped(day: String, checkinId: String, time: String) =
        put(day, checkinId, time, SlotResult(SlotResult.SKIPPED))

    /** A soft alarm was dismissed without doing its steps. */
    fun markDismissed(day: String, checkinId: String, time: String) =
        put(day, checkinId, time, SlotResult(SlotResult.DISMISSED))

    /** Is [p]'s check-in a soft alarm? */
    fun isSoft(p: Pending): Boolean = checkin(p.checkinId)?.soft == true

    /** Forget a time's result (e.g. undo a skip). */
    fun clearResult(day: String, checkinId: String, time: String) {
        db.tx { ResultRows.delete(it, profile, checkinId, day, time) }
    }

    /** Marks task [id] done now: it turns off (no more rings) and moves to Done tasks. */
    fun completeTask(id: String, at: Long = clock.now()) {
        updateCheckin(id) { if (it.isTask) it.copy(enabled = false, doneAt = at) else it }
        pending = pending.filter { it.checkinId != id || it.practice }
    }

    /**
     * A follow-up to task [sourceId]: a new task that continues it, with its name, description,
     * category, time commitment, commitment, sound, snooze and steps (fresh ids), but no
     * triggers (you set when). [active]: on today's list, or in the backlog. Null if there's
     * no such check-in.
     */
    fun createFollowUp(sourceId: String, active: Boolean, newId: String = Store.newId()): Checkin? {
        val src = checkin(sourceId) ?: return null
        val c = Checkin(
            id = newId,
            name = followUpName(src.name),
            times = emptyList(),
            enabled = active,
            steps = src.steps.map { it.copy(id = Store.newId()) },
            soundUri = src.soundUri,
            soundTitle = src.soundTitle,
            category = src.category,
            commitment = src.commitment,
            snoozeMinutes = src.snoozeMinutes,
            voiceSource = src.voiceSource,
            voiceText = src.voiceText,
            voiceHeadphonesOnly = src.voiceHeadphonesOnly,
            task = true,
            description = src.description,
            timeCommitment = src.timeCommitment,
            followsUp = src.id,
        )
        // Right after the task it follows, so My order keeps them together.
        val list = checkins.toMutableList()
        list.add(list.indexOfFirst { it.id == sourceId } + 1, c)
        checkins = list
        return c
    }

    /**
     * "(Follow-Up) Sand the patch": the prefix makes it plain you're on the new task, not the
     * old one. A follow-up of a follow-up gets just the one prefix.
     */
    fun followUpName(name: String): String = FOLLOW_UP_PREFIX + name.removePrefix(FOLLOW_UP_PREFIX)

    /** Tasks that follow up [id]. */
    fun followUpsOf(id: String): List<Checkin> = checkins.filter { it.followsUp == id }

    /** Puts done task [id] back on the list (on again; change its date if it has passed). */
    fun reopenTask(id: String) = updateCheckin(id) { if (it.isTask) it.copy(enabled = true, doneAt = null, doneBy = null) else it }

    /** Every answer on [day], all check-ins and times merged. Handy for tests. */
    fun entry(day: String): Answers? {
        val d = ResultRows.query(db.sql, "profile_id = ? AND day = ?", profile, day)
        var merged: Answers = emptyMap()
        d.values.forEach { days -> days[day]?.values?.forEach { merged = merged + it.result.answers } }
        return merged.ifEmpty { null }
    }

    /** Results logged while a check-in isn't strict are marked soft (see [allResults]). */
    private fun put(day: String, checkinId: String, time: String, r: SlotResult) {
        val soft = r.soft || checkin(checkinId)?.counted == false
        // When: the later answer wins between your devices.
        val slot = ResultRows.Slot(r.copy(soft = soft), if (tracking) clock.now() else null)
        db.tx { ResultRows.put(it, profile, checkinId, day, time, slot) }
        // Doing a task once completes it.
        if (r.status in TASK_DONE_STATUSES) {
            checkin(checkinId)?.takeIf { it.isTask && it.doneAt == null }?.let { completeTask(it.id) }
        }
    }

    // ------------------------------------------------------------ settings

    /** THEME_SYSTEM, THEME_LIGHT or THEME_DARK. */
    var theme: Int
        get() = prefs.getInt(K_THEME, THEME_SYSTEM)
        set(v) = putSetting(K_THEME) { putInt(K_THEME, v) }

    /** Start page view on the current tab: Grouping.UNGROUPED or Grouping.BY_CATEGORY. */
    var view: String
        get() = viewFor(startTab)
        set(v) { setViewFor(startTab, v) }

    /** Each tab has its own view and sort (the Check-ins tab keeps the original keys). */
    private fun tabKey(key: String, tab: String) = if (tab == TAB_CHECKINS) key else "$key.$tab"

    fun viewFor(tab: String): String =
        prefs.getString(tabKey(K_VIEW, tab), Grouping.UNGROUPED) ?: Grouping.UNGROUPED

    fun setViewFor(tab: String, v: String) = tabKey(K_VIEW, tab).let { k -> putSetting(k) { putString(k, v) } }

    /** The tab's sort: one of Grouping.SORTS (My order by default, so tasks keep your priority). */
    fun sortFor(tab: String): String =
        prefs.getString(tabKey(K_SORT, tab), null)?.takeIf { it in Grouping.SORTS } ?: Grouping.SORT_CUSTOM

    fun setSortFor(tab: String, v: String) = tabKey(K_SORT, tab).let { k -> putSetting(k) { putString(k, v) } }

    /**
     * The start page's tab: [TAB_TASKS] (active tasks, and the Done tasks button), [TAB_BACKLOG]
     * (tasks that are off) or [TAB_CHECKINS] (everything that isn't a task). Back to the first
     * whenever you leave the start page.
     */
    var startTab: String
        get() = prefs.getString(K_START_TAB, null)?.takeIf { it in TABS } ?: TABS.first()
        set(v) { prefs.edit().putString(K_START_TAB, v).commit() }

    /** The backlog: tasks that are off and not done, in your order. */
    val backlog: List<Checkin> get() = checkins.filter { it.inBacklog }

    /** Active tasks: on and not done. */
    val activeTasks: List<Checkin> get() = checkins.filter { it.task && it.enabled && it.doneAt == null }

    /** Start page order on the current tab: one of Grouping.SORTS (My order by default). */
    var sort: String
        get() = sortFor(startTab)
        set(v) { setSortFor(startTab, v) }

    /**
     * The one check-in whose card is open on the start page; the rest are folded to a line.
     * None by default, so new ones start folded.
     */
    var expandedCheckin: String?
        get() = prefs.getString(K_EXPANDED_CHECKIN, null)
        set(v) {
            prefs.edit().apply { if (v == null) remove(K_EXPANDED_CHECKIN) else putString(K_EXPANDED_CHECKIN, v) }
                .remove(K_COLLAPSED_CHECKINS).remove(K_STYLE).commit() // the old per-card settings
        }

    /** The order of category groups (Grouping.key of each), as you've dragged them. */
    var groupOrder: List<String>
        get() = prefs.getString(K_GROUP_ORDER, "")!!.split('\n').filter { it.isNotEmpty() }
        set(v) = putSetting(K_GROUP_ORDER) { putString(K_GROUP_ORDER, v.joinToString("\n")) }

    /** Collapsed category groups (Grouping.key of each). */
    var collapsed: Set<String>
        get() = prefs.getStringSet(K_COLLAPSED, emptySet())!!.toSet()
        set(v) = putSetting(K_COLLAPSED) { putStringSet(K_COLLAPSED, v.toSet()) }

    /** Puts the check-ins in the order of [ids] (any not listed keep their place at the end). */
    fun reorder(ids: List<String>) {
        val byId = checkins.associateBy { it.id }
        val ordered = ids.mapNotNull { byId[it] }
        checkins = ordered + checkins.filter { it.id !in ids }
    }

    /** How long the alarm stays quiet after each tap while you work through a check-in. */
    var pauseSeconds: Int
        get() = prefs.getInt(K_PAUSE, DEFAULT_PAUSE).takeIf { it in PAUSE_CHOICES } ?: DEFAULT_PAUSE
        set(v) = putSetting(K_PAUSE) { putInt(K_PAUSE, v) }

    /** The "In…" / "Ring again in…" minutes last picked, offered first next time (this phone only). */
    var quickMinutes: Int
        get() = prefs.getInt(K_QUICK, QUICK_DEFAULT).takeIf { it in 1..QUICK_MAX } ?: QUICK_DEFAULT
        set(v) { prefs.edit().putInt(K_QUICK, v).commit() }

    /** Your name as your connections see it (shared by your devices). */
    var linkName: String
        get() = prefs.getString(K_LINK_NAME, "") ?: ""
        set(v) = putSetting(K_LINK_NAME) { putString(K_LINK_NAME, v) }

    // ------------------------------------------------------------ settings on your other devices

    /**
     * Writes setting [key]; when it changes while syncing, stamps it so your other devices
     * take it (the later change of each setting wins, one setting at a time). Settings about
     * this device or where you are on it (Ring on this device, the open tab and card) aren't
     * shared: see [SYNCED_SETTINGS].
     */
    private fun putSetting(key: String, put: Prefs.Editor.() -> Unit) {
        val before = settingJson(key)
        val e = prefs.edit().apply(put)
        e.commit()
        if (tracking && settingJson(key) != before) setSettingAt(key, clock.now())
    }

    private fun settingsAt(): Map<String, Long> = prefs.getString(K_SETTINGS_AT, null)?.let { s ->
        try { JSONObject(s).let { o -> o.keys().asSequence().associateWith { o.getLong(it) } } } catch (e: Exception) { null }
    } ?: emptyMap()

    private fun setSettingAt(key: String, at: Long) {
        prefs.edit().putString(K_SETTINGS_AT, JSONObject((settingsAt() + (key to at)) as Map<*, *>).toString()).commit()
    }

    /** Setting [key]'s value as JSON (a number, text, or list for a set), or null when not set. */
    private fun settingJson(key: String): String? {
        if (!prefs.contains(key)) return null
        return when (val v = prefs.getAll()[key]) {
            is Set<*> -> JSONArray(v.map { it.toString() }.sorted()).toString()
            is String -> JSONObject.quote(v)
            null -> null
            else -> v.toString()
        }
    }

    /** The shared settings that have changed since syncing: key → (value as JSON, when). */
    fun syncedSettings(): Map<String, Pair<String, Long>> {
        val at = settingsAt()
        return SYNCED_SETTINGS.mapNotNull { k ->
            val t = at[k] ?: return@mapNotNull null
            val v = settingJson(k) ?: return@mapNotNull null
            k to (v to t)
        }.toMap()
    }

    /** Takes setting [key] from another device, if it changed there after here. True when it did. */
    fun takeSetting(key: String, json: String, at: Long): Boolean {
        if (key !in SYNCED_SETTINGS || at <= (settingsAt()[key] ?: 0)) return false
        val e = prefs.edit()
        try {
            when (key) {
                K_THEME, K_PAUSE -> e.putInt(key, json.toInt())
                K_COLLAPSED -> e.putStringSet(key, JSONArray(json).let { a -> (0 until a.length()).map { a.getString(it) }.toSet() })
                else -> e.putString(key, JSONArray("[$json]").getString(0))
            }
        } catch (ex: Exception) { return false }
        e.commit()
        setSettingAt(key, at)
        return true
    }

    /**
     * Starting to sync (as the first device): your list's order and the shared settings
     * you've set count as changed now, so the devices that join take them.
     */
    fun stampForSync(now: Long = clock.now()) {
        prefs.edit().putLong(K_ORDER_AT, now).commit()
        SYNCED_SETTINGS.filter { prefs.contains(it) }.forEach { setSettingAt(it, now) }
    }

    // ------------------------------------------------------------ backup support

    /** All results as JSON (day → check-in → time → result), as backups and your devices have them. */
    fun entriesJson(): JSONObject {
        val out = JSONObject()
        ResultRows.query(db.sql, "profile_id = ?", profile).forEach { (id, days) ->
            days.forEach { (day, slots) ->
                val d = out.optJSONObject(day) ?: JSONObject().also { out.put(day, it) }
                d.put(id, JSONObject().apply { slots.forEach { (time, slot) -> put(time, ResultRows.toJson(slot)) } })
            }
        }
        return out
    }

    /** One time's result as JSON (with when it changed, for syncing); null if none. */
    fun slotJson(day: String, checkinId: String, time: String): JSONObject? = slot(day, checkinId, time)?.let { ResultRows.toJson(it) }

    /** Writes results from JSON as they are, each at its check-in, day and time ([Pending] as the key). */
    fun putSlotsJson(slots: List<Pair<Pending, JSONObject>>) {
        db.tx { w -> slots.forEach { (k, json) -> ResultRows.put(w, profile, k.checkinId, k.day, k.time, ResultRows.fromJson(json)) } }
    }

    /** One check-in's history as JSON: day → time → result. */
    fun historyJson(checkinId: String): JSONObject {
        val out = JSONObject()
        ResultRows.query(db.sql, "profile_id = ? AND checkin_id = ?", profile, checkinId)[checkinId]?.forEach { (day, slots) ->
            out.put(day, JSONObject().apply { slots.forEach { (time, slot) -> put(time, ResultRows.toJson(slot)) } })
        }
        return out
    }

    /** Forgets everything [checkinId] logged. */
    fun deleteHistory(checkinId: String) {
        db.tx { ResultRows.delete(it, profile, checkinId) }
    }

    /**
     * Writes [history] (day → time → result) for [checkinId]. With [merge], times already
     * logged and not in [history] are kept; without it, the check-in's history is replaced.
     */
    fun putHistory(checkinId: String, history: JSONObject, merge: Boolean) {
        db.tx { w ->
            if (!merge) ResultRows.delete(w, profile, checkinId)
            history.keys().forEach { day ->
                val slots = history.optJSONObject(day) ?: return@forEach
                slots.keys().forEach { time ->
                    slots.optJSONObject(time)?.let { ResultRows.put(w, profile, checkinId, day, time, ResultRows.fromJson(it)) }
                }
            }
        }
    }

    /** Deletes this profile's check-ins, results, waiting list, deletions and settings (for tests). */
    fun wipe() = synchronized(lock) {
        db.tx { w -> listOf("checkin", "slot_result", "pending", "deleted_item", "comment", "pending_effect").forEach { w.delete(it, "profile_id = ?", profile) } }
        prefs.edit().clear().commit()
        db.checkinCache.remove(profile)
    }

    fun checkinFromJson(o: JSONObject): Checkin = parseCheckin(o)

    fun checkinToJson(c: Checkin): JSONObject = checkinJson(c)

    companion object {
        private fun questionFromJson(o: JSONObject) = Question.fromJson(o, o.getString("id"))

        /**
         * The step list. Check-ins saved before steps could repeat kept one math / scan /
         * questions setup on the check-in itself plus an order of kinds; those become steps.
         */
        private fun stepsFromJson(o: JSONObject): List<StepConfig> {
            val arr = o.optJSONArray("steps") ?: JSONArray()
            val objects = (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
            if (objects.isNotEmpty() || (arr.length() == 0 && !o.has("mathCount") && !o.has("questions") && !o.has("scanCode"))) {
                return objects.mapNotNull { StepConfig.fromJson(it) }
            }
            val qs = o.optJSONArray("questions") ?: JSONArray()
            val questions = (0 until qs.length()).map { questionFromJson(qs.getJSONObject(it)) }
            val mathCount = o.optInt("mathCount", 0)
            val scanCode = o.optString("scanCode", "").ifEmpty { null }
            val listed = (0 until arr.length()).map { arr.optString(it) }.filter { it in Steps.ALL }
            val configured = buildList {
                if (mathCount > 0) add(Steps.MATH)
                if (scanCode != null) add(Steps.SCAN)
                if (questions.isNotEmpty()) add(Steps.QUESTIONS)
            }
            return (listed + configured).distinct().map { kind ->
                when (kind) {
                    Steps.MATH -> StepConfig(Store.newId(), kind, mathCount = mathCount.coerceAtLeast(1), mathLevel = o.optInt("mathLevel", 3).coerceIn(1, MathGen.LEVELS.size))
                    Steps.SCAN -> StepConfig(Store.newId(), kind, scanCode = scanCode, scanLabel = o.optString("scanLabel", ""))
                    else -> StepConfig(Store.newId(), kind, questions = questions)
                }
            }
        }

        /**
         * A stored check-in, in any form the apps have written (the Go core's model package
         * reads the same forms: shared/core/vectors/models.json).
         */
        fun parseCheckin(o: JSONObject): Checkin {
            val text = o.toString()
            return GoCore.pickChecked(GoCore.MODELS, { "parseCheckin ${o.optString("id")}" }, { parseCheckinKotlin(o) },
                { parseCheckinKotlin(JSONObject(it.normalizeCheckin(text))) }) { g, k ->
                val theirs = JSONObject(g.normalizeCheckin(text))
                if (JsonTrees.same(checkinJsonKotlin(k), theirs, text)) null else "reads it as $theirs"
            }
        }

        private fun parseCheckinKotlin(o: JSONObject): Checkin {
            // Each time is "HH:mm", or {"t": "HH:mm", "days": {…}} when it has its own days.
            val ts = o.optJSONArray("times") ?: JSONArray()
            val c = Checkin(
                id = o.getString("id"),
                name = o.optString("name", "Check-in"),
                times = (0 until ts.length()).mapNotNull { i ->
                    val obj = ts.optJSONObject(i)
                    if (obj != null) {
                        AlarmTime.parse(obj.optString("t"))?.copy(
                            days = obj.optJSONObject("days")?.let { Repeat.fromJson(it) },
                            where = obj.optString("where", Trigger.ANYWHERE).takeIf { it in setOf(Trigger.AT, Trigger.AWAY) } ?: Trigger.ANYWHERE,
                            place = Place.fromJson(obj.optJSONObject("place")),
                        )
                    } else {
                        AlarmTime.parse(ts.optString(i))
                    }
                }.distinct().sorted(),
                repeat = Repeat.fromJson(o.optJSONObject("repeat")),
                enabled = o.optBoolean("enabled", true),
                aboutYesterday = o.optBoolean("aboutYesterday", false),
                steps = stepsFromJson(o),
                soundUri = o.optString("soundUri", "").ifEmpty { null },
                soundTitle = o.optString("soundTitle", ""),
                background = Background.fromJson(o.optJSONObject("background")),
                events = (o.optJSONArray("events") ?: JSONArray()).let { a ->
                    (0 until a.length()).mapNotNull { a.optJSONObject(it) }.map { Trigger.fromJson(it) }.filter { it.isEvent }
                },
                category = o.optString("category", "").trim(),
                commitment = o.optString("commitment", "").takeIf { it in Checkin.COMMITMENTS }
                    ?: if (o.optBoolean("soft", false)) Checkin.SOFT else Checkin.STRICT,
                voiceSource = if (o.optString("voiceSource") == Checkin.VOICE_CLIP) Checkin.VOICE_CLIP else Checkin.VOICE_TEXT,
                voiceText = o.optString("voiceText", ""),
                voiceHeadphonesOnly = o.optBoolean("voiceHeadphonesOnly", true),
                snoozeMinutes = o.optInt("snoozeMinutes", Checkin.DEFAULT_SNOOZE).takeIf { it in Checkin.SNOOZE_CHOICES } ?: Checkin.DEFAULT_SNOOZE,
                description = o.optString("description", ""),
                timeCommitment = o.optString("timeCommitment", "").takeIf { Checkin.timeCommitmentName(it) != null } ?: "",
                followsUp = o.optString("followsUp", "").ifEmpty { null },
                sharedWith = o.optJSONArray("sharedWith")?.let { a -> (0 until a.length()).map { a.getString(it) }.toSet() } ?: emptySet(),
                assignee = o.optString("assignee", ""),
                doneBy = o.optString("doneBy", "").ifEmpty { null },
                linkedFrom = o.optString("linkedFrom", "").ifEmpty { null },
                linkedAssignee = o.optString("linkedAssignee", ""),
                linkedGone = o.optBoolean("linkedGone", false),
                linkedDoneAt = if (o.has("linkedDoneAt")) o.optLong("linkedDoneAt") else null,
                updatedAt = if (o.has("updatedAt")) o.optLong("updatedAt") else null,
                task = o.optBoolean("task", false) && !o.optBoolean("note", false),
                note = o.optBoolean("note", false),
                seeNote = o.optString("seeNote", "").ifEmpty { null },
                doneAt = if (o.has("doneAt")) o.optLong("doneAt") else null,
                backlogAt = if (o.has("backlogAt")) o.optLong("backlogAt") else null,
            ).let { c ->
                // The first tasks were a check-in repeating "once" on a date: now a flag, with the
                // date on each of its times ("On a specific date").
                if (c.repeat.kind != Repeat.ONCE) c
                else c.copy(task = true, repeat = Repeat.EVERY_DAY, times = c.times.map { it.copy(days = c.repeat) })
            }
            // Saved before a check-in could have several kinds of trigger: one "trigger" applied
            // to the whole check-in. An event replaced the times; a place condition applied to all.
            val legacy = o.optJSONObject("trigger")
            if (legacy == null || o.has("events")) return c
            val t = Trigger.fromJson(legacy)
            return when {
                t.isEvent -> c.copy(times = emptyList(), events = listOf(t.copy(days = c.repeat)))
                t.where != Trigger.ANYWHERE && t.place != null -> c.copy(times = c.times.map { it.copy(where = t.where, place = t.place) })
                else -> c
            }
        }

        /** [c] in its canonical stored form. */
        fun checkinJson(c: Checkin): JSONObject {
            val mine = checkinJsonKotlin(c)
            return GoCore.pickChecked(GoCore.MODELS, { "checkinJson ${c.id}" }, { mine },
                { JSONObject(it.normalizeCheckin(mine.toString())) }) { g, k ->
                val theirs = JSONObject(g.normalizeCheckin(k.toString()))
                if (JsonTrees.same(k, theirs, k.toString())) null else "writes it as $theirs"
            }
        }

        private fun checkinJsonKotlin(c: Checkin): JSONObject {
            return JSONObject()
                .put("id", c.id)
                .put("name", c.name)
                .put("times", JSONArray().apply {
                    c.times.forEach { t ->
                        if (t.days == null && !t.usesLocation) {
                            put(t.toString())
                        } else {
                            put(JSONObject().put("t", t.toString()).apply {
                                t.days?.let { put("days", it.toJson()) }
                                if (t.usesLocation) put("where", t.where).put("place", t.place!!.toJson())
                            })
                        }
                    }
                })
                .put("repeat", c.repeat.toJson())
                .put("enabled", c.enabled)
                .put("aboutYesterday", c.aboutYesterday)
                .put("soundUri", c.soundUri ?: "")
                .put("soundTitle", c.soundTitle)
                .put("background", c.background.toJson())
                .put("steps", JSONArray().apply { c.steps.forEach { put(it.toJson()) } })
                .put("events", JSONArray().apply { c.events.forEach { put(it.toJson()) } })
                .put("category", c.category)
                .put("commitment", c.commitment)
                .put("voiceSource", c.voiceSource)
                .put("voiceText", c.voiceText)
                .put("voiceHeadphonesOnly", c.voiceHeadphonesOnly)
                .put("snoozeMinutes", c.snoozeMinutes)
                .apply {
                    // Only when set; apps that don't know them just skip them.
                    if (c.description.isNotEmpty()) put("description", c.description)
                    if (c.timeCommitment.isNotEmpty()) put("timeCommitment", c.timeCommitment)
                    c.followsUp?.let { put("followsUp", it) }
                    if (c.sharedWith.isNotEmpty()) put("sharedWith", JSONArray(c.sharedWith.sorted()))
                    if (c.assignee.isNotEmpty()) put("assignee", c.assignee)
                    c.doneBy?.let { put("doneBy", it) }
                    c.linkedFrom?.let { put("linkedFrom", it) }
                    if (c.linkedAssignee.isNotEmpty()) put("linkedAssignee", c.linkedAssignee)
                    if (c.linkedGone) put("linkedGone", true)
                    c.linkedDoneAt?.let { put("linkedDoneAt", it) }
                    c.updatedAt?.let { put("updatedAt", it) }
                }
                .apply {
                    if (c.task) put("task", true)
                    c.doneAt?.let { put("doneAt", it) }
                    if (c.task) c.backlogAt?.let { put("backlogAt", it) }
                    if (c.note) put("note", true)
                    c.seeNote?.let { put("seeNote", it) }
                }
        }

        private const val DAY_MS = 24L * 60 * 60 * 1000
        const val FOLLOW_UP_PREFIX = "(Follow-Up) "
        /** Checkin.assignee: only you (see [Assign]). */
        const val ASSIGN_ME = Assign.ME
        /** Checkin.linkedAssignee, as the other side sees a shared task (see [Assign]). */
        const val LINK_ANYONE = Assign.ANYONE
        const val LINK_YOU = Assign.YOU
        const val LINK_OWNER = Assign.OWNER
        const val LINK_OTHER = Assign.OTHER
        /** Results that complete a task: done, answered, or (soft) dismissed. */
        private val TASK_DONE_STATUSES = setOf(SlotResult.DONE, SlotResult.ANSWERED, SlotResult.DISMISSED)
        /** The settings' name in [DbPrefs] (and the old preferences file's). */
        const val PREFS = "gist"
        /** Where the old preferences file kept these (see LegacyImport). */
        const val K_CHECKINS = "checkins"
        const val K_PENDING = "pendingList"
        const val K_ENTRIES = "results"
        /** Set once check-ins have been saved (until then: the examples). */
        const val K_CHECKINS_SAVED = "checkinsSaved"
        private const val K_THEME = "theme"
        private const val K_PAUSE = "pauseSeconds"
        private const val K_QUICK = "quickMinutes"
        private const val K_VIEW = "view"
        private const val K_SORT = "sort"
        private const val K_START_TAB = "startTab"
        const val TAB_CHECKINS = "checkins"
        const val TAB_TASKS = "tasks"
        const val TAB_BACKLOG = "backlog"
        const val TAB_NOTES = "notes"
        /** In the order they're shown; Home opens on the first. */
        val TABS = listOf(TAB_TASKS, TAB_BACKLOG, TAB_CHECKINS, TAB_NOTES)

        /** Whether [c] belongs on start page tab [tab] (done tasks have a page of their own). */
        fun onTab(c: Checkin, tab: String): Boolean = when (tab) {
            TAB_TASKS -> c.isTask && !c.inBacklog && !c.taskDone
            TAB_BACKLOG -> c.inBacklog
            TAB_NOTES -> c.isNote
            else -> !c.isTask && !c.isNote
        }
        /** The old Cards / Compact layout setting, read once to carry it over. */
        private const val K_STYLE = "style"
        const val K_DELETED = "deleted"
        private const val K_RING_HERE = "ringHere"
        private const val K_TRACKING = "trackChanges"
        private const val K_EXPANDED_CHECKIN = "expandedCheckin"
        private const val K_COLLAPSED_CHECKINS = "collapsedCheckins"
        private const val K_GROUP_ORDER = "groupOrder"
        private const val K_COLLAPSED = "collapsedGroups"
        private const val K_ORDER_AT = "orderAt"
        private const val K_LINK_NAME = "linkName"
        private const val K_SETTINGS_AT = "settingsAt"
        /**
         * Settings kept in step on your devices. Not these: Ring on this device, the open tab
         * and card, and syncing itself.
         */
        val SYNCED_SETTINGS = listOf(K_THEME, K_PAUSE, K_GROUP_ORDER, K_COLLAPSED, K_LINK_NAME) +
            TABS.flatMap { tab -> listOf(K_VIEW, K_SORT).map { if (tab == TAB_CHECKINS) it else "$it.$tab" } }

        const val DEFAULT_PAUSE = 45

        /** "In…" / "Ring again in…": the minutes offered first, and the most "Other…" allows (a day). */
        const val QUICK_DEFAULT = 30
        const val QUICK_MAX = 24 * 60

        val PAUSE_CHOICES = listOf(15, 30, 45, 60)

        const val THEME_SYSTEM = 0
        const val THEME_LIGHT = 1
        const val THEME_DARK = 2

        fun newId(): String = Ids.newId()

        val DEFAULT_CHECKINS = listOf(
            Checkin(
                id = "morning",
                name = "Morning",
                times = listOf(AlarmTime(7, 0)),
                aboutYesterday = true,
                steps = listOf(StepConfig("morning-q", Steps.QUESTIONS, questions = listOf(
                    Question("latefood", "Did you eat anything after 9 PM last night?"),
                    Question("alcohol", "Did you drink alcohol last night?"),
                ))),
            ),
            Checkin(
                id = "evening",
                name = "Evening",
                times = listOf(AlarmTime(21, 30)),
                steps = listOf(StepConfig("evening-q", Steps.QUESTIONS, questions = listOf(
                    Question("sweetdrink", "Did you drink any sweetened beverages today?"),
                    Question("fastfood", "Did you eat fast food today?"),
                    Question("sweets", "Did you eat anything sweet today?"),
                    Question("veg", "Did you eat vegetables or fruit today?", yesIsGood = true),
                    Question("homecooked", "Did you eat a home-cooked meal today?", yesIsGood = true),
                ))),
            ),
        )
    }
}
